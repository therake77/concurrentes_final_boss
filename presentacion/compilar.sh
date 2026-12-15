#!/bin/sh
# Compiles the deck and the speaker script. Usage: ./compilar.sh [part-number]
cd "$(dirname "$0")" || exit 1
mkdir -p pdf
if [ -n "$1" ]; then
  typst compile presentation.typ --input part="$1" "pdf/part-$1.pdf" && typst compile speech.typ --input part="$1" "pdf/guion-$1.pdf"
else
  typst compile presentation.typ pdf/presentation.pdf && typst compile speech.typ pdf/guion.pdf
fi
