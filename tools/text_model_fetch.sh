#!/bin/bash
# Fetches the iPhone's text reading model (six files) from the model host into build/text-model, checks each file's
# SHA-256 and puts the two packages together, for TextReadingIosTest. Nothing of it goes into the app or the repository.
#   tools/text_model_fetch.sh
# From the app's own model host (ModelList). A file that is not the listed one stops it.
set -euo pipefail
cd "$(dirname "$0")/.."
at="https://raw.githubusercontent.com/Clever9519/models/main/ios"
to=build/text-model
rm -rf "$to"
while read -r name bytes sha; do
  pack="${name%%.*}"
  case "$name" in
    *.Manifest.json) file="$to/$pack.mlpackage/Manifest.json" ;;
    *.model.mlmodel) file="$to/$pack.mlpackage/Data/com.apple.CoreML/model.mlmodel" ;;
    *.weight.bin) file="$to/$pack.mlpackage/Data/com.apple.CoreML/weights/weight.bin" ;;
  esac
  mkdir -p "$(dirname "$file")"
  curl -sSf --retry 3 -o "$file" "$at/$name" || { echo "TEXT MODEL: $name is not on the host"; rm -rf "$to"; exit 1; }
  got=$(openssl dgst -sha256 "$file" | awk '{print $NF}')
  [ "$got" = "$sha" ] && [ "$(wc -c < "$file" | tr -d ' ')" = "$bytes" ] || { echo "TEXT MODEL: $name is another file ($got)"; rm -rf "$to"; exit 1; }
  echo "$name $bytes bytes, SHA-256 as listed"
done <<'LIST'
TextFind.Manifest.json 617 d9b202167946ebaaf46806bbadd1a39a6332f55ec5a9d8a2a2df70daeccde99a
TextFind.model.mlmodel 162863 1ba72d8a6646065d19561a1de7c64119b3a28925e82d9d55e61374b491036265
TextFind.weight.bin 2478400 819a18986764947e2f0724d25668947bff2cf00d2ee0d59a6d678cf462d02060
TextRead.Manifest.json 617 2f4490dfabd80135fad23cebafcc1995c9d7874514285200876c366e5c2591b1
TextRead.model.mlmodel 192155 e3141664a1d6820aa4fdc4df5ca4b1d39f0f3aaec06e9d088c4badd5acddf44c
TextRead.weight.bin 8067436 293528430a609bcfa8f85f51be05226c489eda1d53e6a202ee1e28237de4982e
LIST
