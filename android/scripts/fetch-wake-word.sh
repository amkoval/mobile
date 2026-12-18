#!/usr/bin/env bash
# Downloads the wake-word engine (sherpa-onnx keyword spotting, Apache 2.0) and its English model
# from the official k2-fsa/sherpa-onnx GitHub releases, checks their SHA-256 and puts them where
# the app build reads them:
#   app/libs/sherpa-onnx.aar             the library (Kotlin API + native code)
#   app/build/kws-assets/kws/*           the model files, packed into the APK as assets
# Run from android/ before building the app. A changed file fails the build.
set -euo pipefail

AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
AAR_SHA256="0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
MODEL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile.tar.bz2"
MODEL_SHA256="2e6ac2577310bfa2f4b6b5fab0478b868c9d0b2cb2c51b3e13b50581b588864d"
MODEL_DIR="sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile"

here="$(cd "$(dirname "$0")/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

fetch() { # url sha256 out
  curl -fsSL --retry 3 -o "$3" "$1"
  echo "$2  $3" | sha256sum -c --quiet - || { echo "SHA-256 mismatch for $1" >&2; exit 1; }
}

mkdir -p "$here/app/libs" "$here/app/build/kws-assets/kws"
if ! echo "$AAR_SHA256  $here/app/libs/sherpa-onnx.aar" | sha256sum -c --quiet - 2>/dev/null; then
  fetch "$AAR_URL" "$AAR_SHA256" "$tmp/sherpa-onnx.aar"
  mv "$tmp/sherpa-onnx.aar" "$here/app/libs/sherpa-onnx.aar"
fi

fetch "$MODEL_URL" "$MODEL_SHA256" "$tmp/model.tar.bz2"
tar -xjf "$tmp/model.tar.bz2" -C "$tmp"
out="$here/app/build/kws-assets/kws"
cp "$tmp/$MODEL_DIR/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$out/encoder.int8.onnx"
cp "$tmp/$MODEL_DIR/decoder-epoch-12-avg-2-chunk-16-left-64.onnx" "$out/decoder.onnx"
cp "$tmp/$MODEL_DIR/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$out/joiner.int8.onnx"
cp "$tmp/$MODEL_DIR/tokens.txt" "$out/tokens.txt"
echo "Wake-word engine and model ready."
