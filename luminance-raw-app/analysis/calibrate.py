#!/usr/bin/env python3
"""Calibração: linearidade e fator absoluto (cd/m²).

Subcomandos:

  linearity  Recebe DNGs de uma mesma cena com tempos de exposição diferentes
             (o .json ao lado de cada DNG fornece o tempo) e verifica se
             sinal ∝ tempo de exposição.

      calibrate.py linearity --roi X Y W H img_*.dng [--dark dark_*.dng]

  absolute   Calcula o fator K (cd/m² por unidade de sinal) a partir de um alvo
             medido com luminancímetro de referência. Pode receber vários pontos
             (ajusta reta por origem).

      calibrate.py absolute --roi X Y W H --ref 120 scene1.dng \\
                            --ref 480 scene2.dng
"""
import argparse
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from process_raw import load_bayer, load_meta, subtract_black, bayer_to_planes, mean_stack  # noqa: E402


def roi_mean(path, roi, dark=None):
    m, c, b, white = load_bayer(path)
    sig = subtract_black(m, c, b)
    if dark:
        sig -= mean_stack(dark)
    _, G, _ = bayer_to_planes(sig, c)
    x, y, w, h = roi
    region = G[y:y + h, x:x + w]
    sat = float(np.mean(m >= 0.98 * white))
    return region.mean(), region.std(), sat


def cmd_linearity(a):
    xs, ys, sats = [], [], []
    for p in a.images:
        mean, std, sat = roi_mean(p, a.roi, a.dark)
        t = load_meta(p).get("result_exposure_ns")
        if t is None:
            sys.exit(f"{p}: sem result_exposure_ns no .json; impossível calibrar")
        xs.append(t / 1e9)
        ys.append(mean)
        sats.append(sat)
        print(f"t={t / 1e9:9.6f}s  sinal={mean:10.2f}  sat={sat * 100:.3f}%")

    xs, ys = np.array(xs), np.array(ys)
    ok = np.array(sats) < 0.001          # ignora pontos saturados
    if ok.sum() < 3:
        sys.exit("Menos de 3 pontos válidos (não saturados).")
    k, b = np.polyfit(xs[ok], ys[ok], 1)
    pred = k * xs[ok] + b
    ss_res = np.sum((ys[ok] - pred) ** 2)
    ss_tot = np.sum((ys[ok] - ys[ok].mean()) ** 2)
    r2 = 1 - ss_res / ss_tot
    print(f"\nreta: sinal = {k:.4g} * t + {b:.4g}   R² = {r2:.5f}")
    print("OK: resposta linear" if r2 > 0.99 else "ATENÇÃO: R² < 0,99; verifique faixa/saturação/dark.")


def cmd_absolute(a):
    sig, ref = [], []
    for value, path in a.ref:
        mean, _, sat = roi_mean(path, a.roi, a.dark)
        meta = load_meta(path)
        t = (meta.get("result_exposure_ns") or 1e9) / 1e9
        iso = meta.get("result_iso") or 100
        norm = mean / (t * iso / 100.0)
        sig.append(norm)
        ref.append(float(value))
        print(f"ref={value} cd/m²  sinal normalizado={norm:.4g}  sat={sat * 100:.3f}%")
    sig, ref = np.array(sig), np.array(ref)
    K = float(np.sum(sig * ref) / np.sum(sig * sig))     # ajuste por origem
    resid = ref - K * sig
    print(f"\nK = {K:.6g} cd/m² por unidade de sinal normalizado")
    print(f"erro máx. = {np.max(np.abs(resid) / ref) * 100:.2f}%")
    print(f"use: process_raw.py ... --scale {K:.6g}")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    pl = sub.add_parser("linearity")
    pl.add_argument("images", nargs="+")
    pl.add_argument("--roi", nargs=4, type=int, required=True)
    pl.add_argument("--dark", nargs="*")
    pl.set_defaults(fn=cmd_linearity)

    pa = sub.add_parser("absolute")
    pa.add_argument("--roi", nargs=4, type=int, required=True)
    pa.add_argument("--dark", nargs="*")
    pa.add_argument("--ref", nargs=2, action="append", metavar=("CD_M2", "DNG"), required=True)
    pa.set_defaults(fn=cmd_absolute)

    a = ap.parse_args()
    a.fn(a)


if __name__ == "__main__":
    main()
