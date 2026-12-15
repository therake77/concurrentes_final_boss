// CC4P1 final-exam presentation in four self-contained parts, one per presenter.
//
//   typst compile presentation.typ ../entrega/presentacion.pdf      # full deck
//   typst compile presentation.typ --input part=3 part-3.pdf        # part III only
//   typst compile speech.typ guion.pdf                              # speaker script
#import "theme.typ": *

#let selection = sys.inputs.at("part", default: "all")
#let include-part(n) = selection == "all" or selection == str(n)

#show: theme

#if selection == "all" {
  title-slide(
    subtitle: [Cameras, a Rust detector, neural networks written from scratch and a replicated log with four consensus algorithms],
    course: "CC4P1A Concurrent and Distributed Programming · UNI",
    date: "December 2026",
  )

  slide[Agenda][
    #grid(columns: (1fr, 1fr), column-gutter: 14pt, row-gutter: 12pt,
      ..range(4).map(i => block(width: 100%, inset: 14pt, radius: 4pt, stroke: (left: 4pt + accents.at(i)),
        fill: accents.at(i).lighten(93%), {
          text(weight: "bold", fill: accents.at(i), size: 28pt)[#roman.at(i)]
          linebreak()
          text(weight: "bold", fill: accents.at(i), size: 17pt)[#part-titles.at(i)]
          linebreak()
          text(size: 12pt, fill: muted)[#presenters.at(i)]
        })))
  ]
}

#if include-part(1) { include "part-1.typ" }
#if include-part(2) { include "part-2.typ" }
#if include-part(3) { include "part-3.typ" }
#if include-part(4) { include "part-4.typ" }

#if selection == "all" {
  closing-slide([Thank you!], subtitle: [Questions?])
}
