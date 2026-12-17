#!/bin/sh
# Arma el informe a partir de informe.md (pandoc a Typst, y Typst a PDF). Necesita pandoc, typst y la fuente Fira Sans.
#   ./compilar-informe.sh          borrador: build/informe-borrador.pdf, con cada marca [[RELLENAR …]] como una casilla amarilla
#   ./compilar-informe.sh final    escribe informe.pdf, pero solo si no queda ninguna marca; si queda alguna, la lista con su responsable
# Las instrucciones de arriba de informe.md (entre INICIO-INSTRUCCIONES y FIN-INSTRUCCIONES) no salen en el PDF ni cuentan como marcas.
set -e
cd "$(dirname "$0")"
modo="${1:-borrador}"
case "$modo" in borrador|final) ;; *) echo "uso: $0 [borrador|final]" >&2; exit 2 ;; esac
mkdir -p build figuras

# El cuerpo, sin las instrucciones. Para avisar con el número de línea de informe.md se numera aparte, saltando el mismo bloque.
sed '/<!-- INICIO-INSTRUCCIONES -->/,/<!-- FIN-INSTRUCCIONES -->/d' informe.md > build/informe-sin-instrucciones.md
awk '/INICIO-INSTRUCCIONES/{s=1} !s{print NR": "$0} /FIN-INSTRUCCIONES/{s=0}' informe.md > build/informe-numerado.txt

# Una marca que no cierra en su línea, o con un "]" dentro, no se pinta bien.
if grep '\[\[RELLENAR' build/informe-numerado.txt | grep -v '\]\]' | grep . >/dev/null; then
  echo "hay una marca [[RELLENAR …]] que no cierra en la misma línea:" >&2
  grep '\[\[RELLENAR' build/informe-numerado.txt | grep -v '\]\]' >&2
  exit 1
fi
if grep -E '\[\[RELLENAR[^]]*\][^]]' build/informe-numerado.txt | grep . >/dev/null; then
  echo 'hay una marca [[RELLENAR …]] con un "]" dentro (no se admite):' >&2
  grep -E '\[\[RELLENAR[^]]*\][^]]' build/informe-numerado.txt >&2
  exit 1
fi
pendientes=$(grep -o '\[\[RELLENAR[^]]*\]\]' build/informe-sin-instrucciones.md | wc -l | tr -d ' ')

if [ "$modo" = final ] && [ "$pendientes" -gt 0 ]; then
  echo "NO LISTO: quedan $pendientes marcas [[RELLENAR …]]. Por responsable:" >&2
  grep -o '\[\[RELLENAR[^]]*\]\]' build/informe-sin-instrucciones.md | sed -E 's/^\[\[RELLENAR *· *//; s/ *·.*//; s/\]\]//; s/^\[\[RELLENAR$/(sin responsable)/' | sort | uniq -c | sort -rn >&2
  echo "Primeras 25 (número de línea de informe.md):" >&2
  grep '\[\[RELLENAR' build/informe-numerado.txt | cut -c1-150 | head -25 >&2
  exit 1
fi

# Cada marca pasa a una llamada Typst en línea (comillas y comillas invertidas escapadas).
perl -pe 's/\[\[RELLENAR([^\]]*)\]\]/ my $t = "RELLENAR$1"; $t =~ s{`}{\x27}g; $t =~ s{\\}{\\\\}g; $t =~ s{"}{\\"}g; "`#rellenar(\"$t\")`{=typst}" /ge' \
  build/informe-sin-instrucciones.md > build/informe-con-casillas.md
pandoc -f markdown+raw_attribute -t typst --wrap=preserve build/informe-con-casillas.md -o build/cuerpo.typ
cat informe-preambulo.typ build/cuerpo.typ > build/informe.typ

if [ "$modo" = final ]; then salida=informe.pdf; else salida=build/informe-borrador.pdf; fi
# La raíz es la del repositorio, para que /docs/diagramas/… (los diagramas de protocolo) se encuentren.
typst compile --root .. build/informe.typ "$salida"
echo "escrito entrega/$salida ($pendientes marcas por rellenar)"
