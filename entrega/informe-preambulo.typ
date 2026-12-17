// Preámbulo del informe: lo antepone compilar-informe.sh al Typst que genera pandoc a partir de informe.md.
// Resaltado (no una caja): una marca larga se parte entre líneas en vez de dejar un hueco en el párrafo.
#let rellenar(t) = highlight(fill: rgb("#fff3bf"), stroke: (bottom: 0.9pt + rgb("#c58a00")), extent: 1.5pt,
  top-edge: "ascender", bottom-edge: "descender",
  text(size: 0.9em, weight: "bold", fill: rgb("#7a5600"))[▢ #t])
#let horizontalrule = line(length: 100%, stroke: 0.5pt + luma(200))

#set document(title: "Reconocimiento facial distribuido: informe",
  author: ("Ángel Aarón Flores Alberca", "Amir Abants Canto Gamboa", "Jarem Alexssander Villalobos Palomino", "Jose Estalin Muñoz Diaz"))
#set page(paper: "a4", margin: (x: 2.2cm, y: 2.3cm), numbering: "1",
  footer: context [
    #set text(size: 8.5pt, fill: luma(110))
    Reconocimiento facial distribuido · CC4P1A #h(1fr) #counter(page).display("1")
  ])
#set text(font: "Fira Sans", size: 10.5pt, lang: "es")
#set par(justify: true, leading: 0.62em)
#set heading(numbering: "1.1")
#show heading.where(level: 1): it => { pagebreak(weak: true); v(0.4em); text(size: 1.45em, it); v(0.2em) }
#show heading.where(level: 2): it => { v(0.5em); it; v(0.1em) }
#show raw: set text(font: "DejaVu Sans Mono", size: 0.86em)
#show raw.where(block: false): it => box(fill: luma(240), inset: (x: 2.5pt), outset: (y: 2pt), radius: 2pt, it)
#show table: set text(size: 8.6pt)
#set table(stroke: (x, y) => (top: if y == 0 { 0pt } else { 0.4pt + luma(210) }, bottom: 0.7pt + luma(190)),
  inset: (x: 5pt, y: 4pt))
#show figure.where(kind: table): set block(breakable: true)
#show image: set align(center)

#align(center + horizon)[
  #text(size: 28pt, weight: "bold")[Reconocimiento facial distribuido]
  #v(0.4em)
  #text(size: 14pt)[Cámaras, un detector en Rust, redes neuronales escritas por nosotros y un registro replicado con cuatro algoritmos de consenso]
  #v(2.2em)
  #text(size: 12pt)[Ángel Aarón Flores Alberca · Amir Abants Canto Gamboa \
  Jarem Alexssander Villalobos Palomino · Jose Estalin Muñoz Diaz]
  #v(1.4em)
  #text(size: 11pt, fill: luma(90))[CC4P1A Programación Concurrente y Distribuida · UNI · 2026-II · Examen final]
]
#pagebreak()
#outline(title: "Contenido", depth: 2)
#pagebreak()
