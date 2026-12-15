// Speaker script: one speech per slide, numbered like the deck's footer
// ("I·3" = Part I, slide 3; "I·0" = the part cover). Each part lives in its own file.
//
//   typst compile speech.typ guion.pdf                     # whole script
//   typst compile speech.typ --input part=2 guion-2.pdf    # part II only
//
// The text is a guide: say it in your own words, but keep the numbers exact. The
// figures quoted here are the ones on the slides; if a measurement changes, update both.
#import "speech-lib.typ": *

#let selection = sys.inputs.at("part", default: "all")
#let wanted(n) = selection == "all" or selection == str(n)
// Each part file is only evaluated when it is selected, so a part that is still being
// written never breaks the compilation of the others.
#let slides-1 = if wanted(1) { import "speech-1.typ": slides; slides } else { () }
#let slides-2 = if wanted(2) { import "speech-2.typ": slides; slides } else { () }
#let slides-3 = if wanted(3) { import "speech-3.typ": slides; slides } else { () }
#let slides-4 = if wanted(4) { import "speech-4.typ": slides; slides } else { () }
#let opening = if selection == "all" { import "speech-1.typ": opening; opening } else { none }
#let closing = if selection == "all" { import "speech-4.typ": closing; closing } else { none }

#set document(title: "Distributed Face Recognition — Speaker script")
#set page(paper: "a4", margin: (x: 2cm, y: 1.8cm), numbering: "1 / 1",
  footer: context align(right, text(size: 9pt, fill: luma(110))[Distributed face recognition · speaker script · #counter(page).display("1 / 1", both: true)]))
#set text(font: "Fira Sans", size: 11.5pt, lang: "en")
#set par(justify: true, leading: 0.62em)

#align(center)[
  #text(size: 22pt, weight: "bold")[Distributed Face Recognition — Speaker script]
  #v(-0.4em)
  #text(size: 11pt, fill: luma(90))[CC4P1A Concurrent and Distributed Programming · Final exam \
    One speech per slide. Labels match the slide footer: "II·1" is Part II, slide 1; "·0" is the part cover. \
    The text is a guide: say it in your own words, but keep the numbers exact.]
]

#if selection == "all" { block(width: 100%, inset: 10pt, fill: luma(245), radius: 4pt, opening) }
#if wanted(1) { part(1, slides-1) }
#if wanted(2) { part(2, slides-2) }
#if wanted(3) { part(3, slides-3) }
#if wanted(4) { part(4, slides-4) }
#if selection == "all" { v(1em); block(width: 100%, inset: 10pt, fill: luma(245), radius: 4pt, closing) }
