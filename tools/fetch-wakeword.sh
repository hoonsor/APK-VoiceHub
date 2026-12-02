#!/usr/bin/env bash
# 下載 LAB 版喚醒詞引擎（sherpa-onnx AAR）、中文關鍵字模型與離線語音辨識模型，核對 SHA-256 後放到 Gradle 要的位置。
# 這些檔案約 90 MB，不進 Git；CI 與本機建置 LAB 版前都要先跑一次（已存在且雜湊正確就跳過）。
# 來源：k2-fsa/sherpa-onnx 官方 GitHub Releases（Apache-2.0）。模型在手機本機執行，不連網。
set -euo pipefail
cd "$(dirname "$0")/.."

AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-2.0.1.aar"
AAR_SHA="a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7"
MODEL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01-mobile.tar.bz2"
MODEL_SHA="b812a043aef628a6915f89cb9a94e55f8e87e89ff904b516f822d7e0a3e6de2b"
# 離線語音辨識（指令模式）：串流 Zipformer2 CTC 中文小模型 int8。官方沒公開雜湊，這是 2026-12-02 下載後自己算的
ASR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01.tar.bz2"
ASR_SHA="b3b309f7ce4a737195fcc6963ea19b0653a7d3401580af5ae0d3e284cbb71f0b"

AAR=app/libs-lab/sherpa-onnx-2.0.1.aar
KWS=app/src/lab/assets/kws
ASR=app/src/lab/assets/asr
CACHE="${WAKEWORD_CACHE:-$HOME/.cache/hoonsor-wakeword}"
mkdir -p "$(dirname "$AAR")" "$KWS" "$ASR" "$CACHE"

sha() { sha256sum "$1" | cut -d' ' -f1; }

# 下載到快取（可續傳），雜湊不符就刪掉重抓一次
fetch() { # url sha 目的檔
  local url=$1 want=$2 out=$3
  if [ -f "$out" ] && [ "$(sha "$out")" = "$want" ]; then return 0; fi
  for attempt in 1 2; do
    curl -fSL --retry 5 --retry-delay 3 -C - -o "$out" "$url" || true
    if [ -f "$out" ] && [ "$(sha "$out")" = "$want" ]; then return 0; fi
    echo "雜湊不符，重新下載：$url" >&2
    rm -f "$out"
  done
  echo "下載失敗或雜湊不符：$url" >&2
  exit 1
}

fetch "$AAR_URL" "$AAR_SHA" "$CACHE/sherpa-onnx-2.0.1.aar"
cp "$CACHE/sherpa-onnx-2.0.1.aar" "$AAR"

if [ ! -f "$KWS/encoder.onnx" ] || [ ! -f "$KWS/tokens.txt" ]; then
  fetch "$MODEL_URL" "$MODEL_SHA" "$CACHE/kws-wenetspeech-mobile.tar.bz2"
  tmp=$(mktemp -d)
  tar -xjf "$CACHE/kws-wenetspeech-mobile.tar.bz2" -C "$tmp"
  dir=$(find "$tmp" -maxdepth 1 -mindepth 1 -type d | head -1)
  # 手機用 int8 量化版（較小、較省電）；沒有就用一般版
  pick() { ls "$dir"/$1*int8.onnx 2>/dev/null | grep -v epoch-99 | head -1 || true; }
  for part in encoder decoder joiner; do
    f=$(pick "$part")
    [ -n "$f" ] || f=$(ls "$dir"/$part*.onnx | head -1)
    cp "$f" "$KWS/$part.onnx"
  done
  cp "$dir/tokens.txt" "$KWS/tokens.txt"
  rm -rf "$tmp"
fi
# 離線辨識只需要模型與 tokens（bbpe.model、test_wavs 不打包，省 APK 大小）
if [ ! -f "$ASR/model.int8.onnx" ] || [ ! -f "$ASR/tokens.txt" ]; then
  fetch "$ASR_URL" "$ASR_SHA" "$CACHE/asr-zh-ctc-small-int8.tar.bz2"
  tmp=$(mktemp -d)
  tar -xjf "$CACHE/asr-zh-ctc-small-int8.tar.bz2" -C "$tmp"
  dir=$(find "$tmp" -maxdepth 1 -mindepth 1 -type d | head -1)
  cp "$dir/model.int8.onnx" "$ASR/model.int8.onnx"
  cp "$dir/tokens.txt" "$ASR/tokens.txt"
  rm -rf "$tmp"
fi
echo "喚醒詞引擎就緒：$AAR、$KWS"
echo "離線辨識模型就緒：$ASR"
