#!/usr/bin/env python3
"""Processamento linear de DNGs RAW para medir luminância relativa.

Etapas (sem demosaico "bonito", sem tone mapping, sem balanço de branco):
  1. subtrai black level por canal Bayer
  2. subtrai dark frame médio (mesmo ISO/tempo/temperatura aproximada)
  3. divide pelo flat-field (corrige vinheta / lens shading)
  4. normaliza por tempo de exposição e ganho (ISO)
  5. combina canais em luminância relativa

Uso:
  process_raw.py scene.dng [--dark dark1.dng dark2.dng ...] [--flat flat.dng ...]
                 [--roi x y w h] [--channel G|Y] [--scale K]

--scale K multiplica o resultado (fator de calibração em cd/m² por unidade; ver calibrate.py).
"""
import argparse
import json
import os

import numpy as np
import rawpy

# Matriz linear sRGB -> Y (Rec.709)
Y_WEIGHTS = np.array([0.2126, 0.7152, 0.0722])


def load_meta(dng_path):
    """Lê o .json gerado pelo app Android ao lado do .dng (se existir)."""
    jp = os.path.splitext(dng_path)[0] + ".json"
    if os.path.exists(jp):
        with open(jp) as f:
            return json.load(f)
    return {}


def load_bayer(path):
    """Retorna mosaico Bayer bruto (float64), cores por pixel e black/white levels.

    Os dados NÃO passam por nenhum pipeline de imagem.
    """
    with rawpy.imread(path) as raw:
        mosaic = raw.raw_image_visible.astype(np.float64)
        colors = raw.raw_colors_visible.copy()   # 0=R, 1=G1, 2=B, 3=G2
        black = np.array(raw.black_level_per_channel, dtype=np.float64)
        white = float(raw.white_level)
    return mosaic, colors, black, white


def subtract_black(mosaic, colors, black):
    out = mosaic.copy()
    for ch in range(4):
        out[colors == ch] -= black[ch]
    return out


def mean_stack(paths):
    """Média de vários frames já com black level removido; reduz ruído temporal."""
    acc = None
    for p in paths:
        m, c, b, _ = load_bayer(p)
        m = subtract_black(m, c, b)
        acc = m if acc is None else acc + m
    return acc / len(paths)


def bayer_to_planes(mosaic, colors):
    """Para um quad Bayer 2x2, devolve médias R, G, B (resolução metade)."""
    h, w = mosaic.shape
    h -= h % 2
    w -= w % 2
    m = mosaic[:h, :w]
    c = colors[:h, :w]
    quad = lambda a, dy, dx: a[dy::2, dx::2]
    planes = {k: [] for k in range(4)}
    for dy in (0, 1):
        for dx in (0, 1):
            planes[int(quad(c, dy, dx)[0, 0])].append(quad(m, dy, dx))
    R = np.mean(planes[0], axis=0)
    G = np.mean(planes[1] + planes[3], axis=0)
    B = np.mean(planes[2], axis=0)
    return R, G, B


def luminance_map(scene, dark=None, flat=None, channel="G", scale=1.0):
    """Mapa de luminância relativa (proporcional à luz recebida).

    scene/dark/flat: listas de caminhos .dng. Retorna (mapa, saturados_fraction).
    """
    mosaic, colors, black, white = load_bayer(scene[0])
    meta = load_meta(scene[0])
    sig = subtract_black(mosaic, colors, black)
    if len(scene) > 1:
        sig = mean_stack(scene)

    if dark:
        sig -= mean_stack(dark)

    if flat:
        flat_img = mean_stack(flat)
        if dark:
            flat_img -= mean_stack(dark)
        # Normaliza por canal Bayer para preservar a escala de cada canal.
        for ch in range(4):
            sel = colors == ch
            flat_img[sel] /= np.median(flat_img[sel])
        sig /= np.clip(flat_img, 1e-3, None)

    # Fração de pixels perto da saturação (resultado nesses pontos não é confiável)
    sat = float(np.mean(mosaic >= 0.98 * white))

    R, G, B = bayer_to_planes(sig, colors)
    if channel == "G":
        lum = G
    else:
        lum = Y_WEIGHTS[0] * R + Y_WEIGHTS[1] * G + Y_WEIGHTS[2] * B

    # Normaliza por tempo de exposição e ganho
    t = (meta.get("result_exposure_ns") or meta.get("requested_exposure_ns") or 1e9) / 1e9
    iso = meta.get("result_iso") or meta.get("requested_iso") or 100
    lum = lum / (t * (iso / 100.0))
    return lum * scale, sat


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scene", nargs="+", help="um ou mais .dng da cena (serão promediados)")
    ap.add_argument("--dark", nargs="*", help=".dng de dark frames")
    ap.add_argument("--flat", nargs="*", help=".dng de flat-field")
    ap.add_argument("--roi", nargs=4, type=int, metavar=("X", "Y", "W", "H"),
                    help="região de interesse (em pixels do mapa de metade da resolução)")
    ap.add_argument("--channel", choices=["G", "Y"], default="G")
    ap.add_argument("--scale", type=float, default=1.0, help="fator de calibração (cd/m² por unidade)")
    ap.add_argument("--save", help="salvar mapa como .npy")
    a = ap.parse_args()

    lum, sat = luminance_map(a.scene, a.dark, a.flat, a.channel, a.scale)
    print(f"mapa: {lum.shape[1]}x{lum.shape[0]}  saturados: {sat * 100:.3f}%")
    if sat > 0.001:
        print("AVISO: pixels saturados; reduza exposição/ISO ou use bracketing.")

    region = lum
    if a.roi:
        x, y, w, h = a.roi
        region = lum[y:y + h, x:x + w]
    print(f"média = {region.mean():.6g}   desvio = {region.std():.6g}   "
          f"CV = {100 * region.std() / max(region.mean(), 1e-12):.3f}%")

    if a.save:
        np.save(a.save, lum)
        print(f"salvo em {a.save}")


if __name__ == "__main__":
    main()
