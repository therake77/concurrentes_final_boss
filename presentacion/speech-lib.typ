// Helpers shared by speech.typ and the per-part speech-N.typ files.
#import "theme.typ": accents, roman, part-titles, presenters

#let wpm = 130 // speaking pace used for the time estimates
#let words(s) = s.split(" ").filter(w => w != "").len()
#let seconds(s) = calc.round(words(s) / wpm * 60)
#let fmt-time(sec) = if sec < 60 [#sec s] else [#calc.floor(sec / 60) min #calc.rem(sec, 60) s]

// slides: array of (label, slide title, speech).
#let part(n, slides) = {
  let c = accents.at(n - 1)
  let total = slides.map(s => seconds(s.at(2))).sum()
  if n > 1 { pagebreak(weak: true) }
  block(width: 100%, inset: (x: 12pt, y: 10pt), fill: c, radius: 4pt, {
    set text(fill: white)
    text(size: 10pt)[Part #roman.at(n - 1) of IV]
    linebreak()
    text(size: 18pt, weight: "bold", part-titles.at(n - 1))
    linebreak()
    text(size: 10pt)[#slides.len() slides · about #fmt-time(total) at #wpm words per minute#if presenters.at(n - 1) != none [ · Presenter: #presenters.at(n - 1)]]
  })
  v(0.6em)
  for (label, title, speech) in slides {
    block(width: 100%, breakable: false, above: 1.1em, stroke: (left: 3pt + c), inset: (left: 10pt, y: 2pt), {
      text(weight: "bold", fill: c)[#roman.at(n - 1)·#label]
      h(0.5em)
      text(weight: "bold", title)
      h(1fr)
      text(size: 9pt, fill: luma(110))[#words(speech) words · #fmt-time(seconds(speech))]
      v(-0.3em)
      speech
    })
  }
}
