# Luminância RAW (Android)

App Android que mostra e grava o **RAW linear do sensor** (sem demosaico, redução de ruído, nitidez, HDR ou curva de tons) para medir luminosidade. A explicação científica completa, para leigos, está **dentro do app** (botão *Como funciona*).

## Instalar o APK

`dist/LuminanciaRAW-debug.apk` (assinado com a chave de debug).

1. Copie o arquivo para o celular e abra-o (permita "instalar apps de fontes desconhecidas" quando o Android pedir).
2. Ou, com o celular em modo depuração USB: `adb install -r dist/LuminanciaRAW-debug.apk`.

Requisitos: Android 10 (API 29) ou superior e uma câmera traseira com **RAW + controle manual do sensor** liberados a apps de terceiros. O botão *Diagnóstico* mostra o que o seu aparelho oferece.

## O que o app tem

- Pré-visualização desenhada pelo próprio app a partir do RAW (stream contínuo de `RAW_SENSOR`).
- Modos: cinza linear, cinza com gama, falsa cor, mosaico bruto (pixels reais com a cor do filtro de Bayer).
- ISO, exposição e foco manuais; tudo automático desligado; processamentos do ISP desligados quando o aparelho permite.
- Zebra (magenta = saturado, azul = abaixo do preto), histograma linear, ROI móvel com média/σ/SNR em resolução total.
- Gravação de rajadas **Cena / Dark / Flat** em DNG + JSON em `Download/LuminanceRAW/`.
- Teste de linearidade automático (exposição dobrando, ajuste linear, R²).
- Calibração absoluta (K, em cd/m²) a partir de um alvo medido com luminancímetro.
- Telas de Diagnóstico do aparelho e de explicação científica / limitações.

## Compilar

```bash
export ANDROID_HOME=/caminho/do/android-sdk      # com platforms;android-34 e build-tools;34.0.0
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew testDebugUnitTest assembleDebug        # APK em app/build/outputs/apk/debug/
```

Os testes unitários (`app/src/test`) verificam a matemática de pixels (black level, linearidade, saturação, mosaico) sem precisar de celular.

## Análise no computador

`analysis/process_raw.py` e `analysis/calibrate.py` leem os DNG/JSON gravados (requer `pip install rawpy numpy`) e calculam luminância relativa com dark e flat, e a linearidade/calibração absoluta.

```bash
python analysis/process_raw.py scene_*.dng --dark dark_*.dng --flat flat_*.dng --roi 900 700 100 100
```

## Status de validação

Compilado e testado (8 testes unitários) em ambiente Linux. **Ainda não foi executado em um celular real**: o código Camera2 depende do comportamento de cada fabricante. Se algo falhar no seu aparelho, veja o texto da linha de status do app e o Diagnóstico.
