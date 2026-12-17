// Slide theme for the CC4P1 final-exam presentation (16:9, no slide packages). Derived from the Dog Messenger deck.
//
// Each part has its own accent colour, cover and numbering ("Part II · 2 / 3"), so it can be
// presented and compiled on its own:
//   typst compile presentation.typ --input part=2 part-2.pdf
#import "@preview/cetz:0.5.2"

// ---- Palette ------------------------------------------------------------------
#let ink = rgb("#1d232b")
#let muted = rgb("#5b6672")
#let light = rgb("#e6eaee")
#let soft = rgb("#f5f7f9")
#let accents = (
  rgb("#2b5c8a"), // Part I: system, architecture and cameras
  rgb("#22785f"), // Part II: detector, Android client and accuracy
  rgb("#8a3557"), // Part III: consensus
  rgb("#b35a1f"), // Part IV: AI subsystem and benchmarks
)
// Chart colours: consensus algorithms always in this order: VR, Tendermint, Narwhal, HotStuff.
#let series-colors = (rgb("#2b5c8a"), rgb("#22785f"), rgb("#b35a1f"), rgb("#8a3557"), rgb("#6b5ca5"), rgb("#7a7a7a"))

#let authors = ("Ángel Aarón Flores Alberca", "Jose Estalin Muñoz Diaz",
  "Jarem Alexssander Villalobos Palomino", "Amir Abants Canto Gamboa")
// Presenter of each part, in order I–IV (none = not shown on the part cover).
#let presenters = ("Jarem Alexssander Villalobos Palomino", "Amir Abants Canto Gamboa",
  "Ángel Aarón Flores Alberca", "Jose Estalin Muñoz Diaz")

#let current-part = state("current-part", 0)
#let part-titles = ("System, architecture and cameras", "Detector, Android and accuracy",
  "Consensus", "AI subsystem and benchmarks")
#let roman = ("I", "II", "III", "IV")

#let accent() = accents.at(calc.max(current-part.get() - 1, 0))

// ---- Document ----------------------------------------------------------------------
#let theme(body) = {
  set document(title: "Distributed Face Recognition — Presentation", author: authors)
  set text(font: "Fira Sans", size: 16pt, lang: "en", fill: ink)
  set par(justify: false, leading: 0.55em)
  show math.equation: set text(font: "New Computer Modern Math")
  show raw: set text(font: "DejaVu Sans Mono")
  show raw.where(block: false): it => box(fill: light, inset: (x: 3pt), outset: (y: 2.5pt), radius: 2pt,
    text(size: 0.84em, it))
  show raw.where(block: true): it => block(fill: soft, inset: 9pt, radius: 4pt, width: 100%,
    stroke: (left: 2.5pt + light), text(size: 0.76em, it))
  set list(marker: (text(fill: muted)[•], text(fill: muted)[–]), spacing: 0.6em)
  set enum(spacing: 0.6em)
  set table(stroke: (x, y) => (top: if y == 0 { 0pt } else { 0.4pt + light }, bottom: 0.8pt + light),
    inset: (x: 7pt, y: 5pt))
  show table: set text(size: 0.9em)
  show strong: it => context text(fill: accent(), it)

  set page(
    paper: "presentation-16-9",
    margin: (x: 1.5cm, top: 1.25cm, bottom: 1.15cm),
    fill: white,
    footer: context {
      let here-page = here().page()
      if query(<cover>).any(m => m.location().page() == here-page) { return }
      let p = current-part.get()
      let ends = query(<end-part>).filter(m => m.value == p)
      let total = if ends.len() > 0 { counter(page).at(ends.first().location()).first() } else { none }
      let current = counter(page).get().first()
      set text(size: 9pt, fill: muted)
      if total != none {
        // progress bar within the part
        place(top + left, dy: -6pt, box(width: 100%, height: 2pt, fill: light))
        place(top + left, dy: -6pt, box(width: 100% * calc.min(current / total, 1), height: 2pt, fill: accent()))
      }
      grid(columns: (1fr, auto), align: (left, right),
        [Distributed face recognition · CC4P1A Concurrent and Distributed Programming · 2026-II],
        if p > 0 [#text(fill: accent(), weight: "bold")[Part #roman.at(p - 1)] · #(str(current) + if total != none { " / " + str(total) } else { "" })])
    },
  )

  // Slide title = level-2 heading (shows up in the PDF bookmarks).
  show heading.where(level: 2): it => context {
    block(below: 0.75em, {
      text(size: 24pt, weight: "bold", fill: accent(), it.body)
      v(-0.35em)
      box(width: 2.2cm, height: 2.5pt, fill: accent())
    })
  }
  show heading.where(level: 1): it => text(size: 0pt, it.body)
  show heading.where(level: 3): it => block(above: 0.5em, below: 0.45em, text(size: 1.08em, weight: "bold", it.body))
  body
}

// Bold table header (without the accent colour of *strong*).
#let th(..cells) = table.header(..cells.pos().map(c => text(weight: "bold", c)))

// ---- Slides --------------------------------------------------------------------------
#let slide(title, body) = {
  pagebreak(weak: true)
  heading(level: 2, title)
  body
}

#let title-slide(subtitle: none, course: none, professor: none, date: none) = page(
  fill: ink, margin: (x: 2cm, y: 1.6cm), footer: none, {
  [#metadata("cover") <cover>]
  set text(fill: white)
  v(1fr)
  text(size: 13pt, fill: rgb("#aab7c4"))[#course · 2026-II]
  v(0.4em)
  text(size: 40pt, weight: "bold")[Distributed Face Recognition]
  v(0.2em)
  text(size: 19pt)[#subtitle]
  v(0.8em)
  grid(columns: 4, column-gutter: 4pt, ..accents.map(c => box(width: 1.6cm, height: 5pt, fill: c)))
  v(1fr)
  grid(columns: (1fr, auto), align: (left + bottom, right + bottom),
    text(size: 13pt)[#authors.slice(0, 2).join(" · ") \ #authors.slice(2).join(" · ")
      #if professor != none [ \ #text(fill: rgb("#aab7c4"))[Professor: #professor]]],
    text(size: 12pt, fill: rgb("#aab7c4"))[#date])
})

// Closing page, same look as the title slide.
#let closing-slide(title, subtitle: none) = page(fill: ink, margin: (x: 2cm, y: 1.6cm), footer: none, {
  [#metadata("cover") <cover>]
  set text(fill: white)
  v(1fr)
  text(size: 40pt, weight: "bold", title)
  v(0.2em)
  if subtitle != none { text(size: 19pt, fill: rgb("#aab7c4"), subtitle) }
  v(0.8em)
  grid(columns: 4, column-gutter: 4pt, ..accents.map(c => box(width: 1.6cm, height: 5pt, fill: c)))
  v(1fr)
  text(size: 12pt, fill: rgb("#aab7c4"))[Distributed face recognition · CC4P1A Concurrent and Distributed Programming · 2026-II]
})

#let part-cover(n, presenter: none, topics: ()) = page(fill: white, margin: 0pt, footer: none, {
  current-part.update(n)
  counter(page).update(0)
  place(hide(heading(level: 1, outlined: true, bookmarked: true,
    [Part #roman.at(n - 1): #part-titles.at(n - 1)])))
  [#metadata("cover") <cover>]
  let c = accents.at(n - 1)
  grid(columns: (36%, 1fr), rows: 100%,
    box(fill: c, width: 100%, height: 100%, inset: (x: 1.4cm, y: 1.4cm), {
      set text(fill: white)
      text(size: 14pt)[Face recognition]
      v(1fr)
      text(size: 96pt, weight: "bold")[#roman.at(n - 1)]
      v(-0.6em)
      text(size: 14pt)[Part #n of 4]
    }),
    box(width: 100%, height: 100%, inset: (x: 1.4cm, y: 1.4cm), {
      v(1fr)
      text(size: 30pt, weight: "bold", fill: c)[#part-titles.at(n - 1)]
      v(0.7em)
      set text(size: 14pt, fill: muted)
      for (i, t) in topics.enumerate() [
        #box(width: 1.4em, text(fill: c, weight: "bold")[#(i + 1)]) #t \
      ]
      v(1fr)
      if presenter != none { text(size: 12pt)[Presenter: #presenter] }
    }),
  )
})

#let end-part(n) = [#metadata(n) <end-part>]

// ---- Content blocks -------------------------------------------------------------------
#let callout(title: none, filled: true, body) = context {
  let c = accent()
  block(width: 100%, inset: 9pt, radius: 4pt,
    fill: if filled { c.lighten(92%) } else { none },
    stroke: (left: 3pt + c), {
      if title != none { text(weight: "bold", fill: c, title); v(-0.2em) }
      body
    })
}

#let note(body) = block(width: 100%, inset: 8pt, radius: 4pt, fill: soft,
  text(size: 0.85em, fill: muted, body))

#let warn(title, body) = block(width: 100%, inset: 9pt, radius: 4pt,
  fill: rgb("#fdf1e8"), stroke: (left: 3pt + rgb("#c0541a")), {
    text(weight: "bold", fill: rgb("#c0541a"), title); v(-0.2em); body
  })

// A value that has not been measured yet. Yellow and dashed on purpose: it must never go unnoticed.
// `./compilar.sh final` refuses to produce the delivery PDF while any of these is left (see RELLENAR.md).
#let todo = box(fill: rgb("#fff3bf"), stroke: (paint: rgb("#c58a00"), dash: "dashed", thickness: 0.8pt),
  inset: (x: 3pt, y: 0pt), outset: (y: 2pt), radius: 2pt, text(size: 0.78em, weight: "bold", fill: rgb("#7a5600"))[FILL])

// Headline figure: large value and a short description.
#let stat(value, desc) = context block(width: 100%, inset: (x: 8pt, y: 7pt), radius: 4pt,
  fill: accent().lighten(92%), {
    text(size: 22pt, weight: "bold", fill: accent(), value)
    linebreak()
    text(size: 10.5pt, fill: muted, desc)
  })

// ---- Diagrams (cetz) ------------------------------------------------------------------
// Sequence diagram. actors: array of names; messages: array of (from, to, label),
// with from == to for a note on that lifeline. Arrows use the part accent.
#let sequence(actors, messages, spacing: 3.2, step: 0.62, length: 1cm) = context {
  let c = accent()
  cetz.canvas(length: length, {
    import cetz.draw: *
    let top = (messages.len() + 0.6) * step
    let x(i) = i * spacing
    for (i, a) in actors.enumerate() {
      rect((x(i) - 1.05, top), (x(i) + 1.05, top + 0.6), fill: c.lighten(85%), stroke: 0.8pt + c, radius: 2pt)
      content((x(i), top + 0.3), text(size: 11pt, weight: "bold", a))
      line((x(i), top), (x(i), 0), stroke: (paint: muted, dash: "dashed", thickness: 0.6pt))
    }
    for (k, (a, b, label)) in messages.enumerate() {
      let y = top - (k + 0.8) * step
      if a == b {
        content((x(a), y), box(fill: rgb("#fff7d6"), stroke: 0.5pt + rgb("#e0c96a"), inset: 3pt, radius: 2pt,
          text(size: 11pt, label)))
      } else {
        line((x(a), y), (x(b), y), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        content(((x(a) + x(b)) / 2, y + 0.04), text(size: 11pt, label), anchor: "south")
      }
    }
  })
}

// Horizontal bars, one colour per row: rows of (label, value, shown text).
#let hbars(rows, width: 9, bar-height: 0.45, colors: series-colors) = {
  let xm = calc.max(..rows.map(r => r.at(1)))
  cetz.canvas(length: 1cm, {
    import cetz.draw: *
    let gap = 0.25
    let height = rows.len() * (bar-height + gap)
    for (i, (label, value, shown)) in rows.enumerate() {
      let y = height - (i + 1) * (bar-height + gap) + gap / 2
      content((-0.15, y + bar-height / 2), text(size: 11pt, label), anchor: "east")
      rect((0, y), (value / xm * width, y + bar-height), fill: colors.at(i), stroke: none)
      content((value / xm * width + 0.12, y + bar-height / 2), text(size: 11pt, fill: muted, shown), anchor: "west")
    }
    line((0, 0), (0, height), stroke: 0.7pt + muted)
  })
}
