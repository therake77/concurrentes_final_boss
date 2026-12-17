#!/bin/sh
# Compiles the deck and the speaker script.
#   ./compilar.sh          whole deck and script into pdf/
#   ./compilar.sh N        only part N into pdf/
#   ./compilar.sh final    the deck for delivery, ../entrega/presentacion.pdf. It refuses (and writes nothing there) while any
#                          yellow FILL box or the word "pending" is left in the PDF. What is left to fill: RELLENAR.md
cd "$(dirname "$0")" || exit 1
mkdir -p pdf
case "$1" in
  final)
    typst compile presentation.typ pdf/borrador-final.pdf || exit 1
    if ! command -v pdftotext >/dev/null 2>&1; then
      echo "falta pdftotext (poppler): no puedo comprobar lo pendiente, no se escribe ../entrega/presentacion.pdf" >&2
      exit 1
    fi
    texto=$(pdftotext pdf/borrador-final.pdf -)
    cajas=$(printf '%s\n' "$texto" | grep -c -w 'FILL')
    pend=$(printf '%s\n' "$texto" | grep -c -i -w 'pending')
    if [ "$cajas" -gt 0 ] || [ "$pend" -gt 0 ]; then
      echo "NO LISTA: $cajas casillas FILL y $pend líneas con \"pending\". Falta rellenar (ver RELLENAR.md):" >&2
      printf '%s\n' "$texto" | grep -n -i -w -E 'FILL|pending' | head -40 >&2
      exit 1
    fi
    mkdir -p ../entrega
    cp pdf/borrador-final.pdf ../entrega/presentacion.pdf && echo "escrito ../entrega/presentacion.pdf"
    ;;
  "")
    typst compile presentation.typ pdf/presentation.pdf && typst compile speech.typ pdf/guion.pdf
    ;;
  *)
    typst compile presentation.typ --input part="$1" "pdf/part-$1.pdf" && typst compile speech.typ --input part="$1" "pdf/guion-$1.pdf"
    ;;
esac
