// Part III — Consensus (presenter: Ángel Aarón Flores Alberca).
// Sources are noted next to each figure: repo paths are relative to the `concurrentes_final_boss` checkout on main
// (57eeac1); "report NN" = final-externo/analisis-14dic/NN-*.md; "run 14 Dec" = executed while preparing this deck
// (summarised in notas-3.md). Pending measurements and open points: notas-3.md.
#import "theme.typ": *

// ---- local helpers (not in theme.typ) ------------------------------------------------------------
// Monospace label for diagrams (the theme's inline `raw` rule shrinks text too much inside cetz).
#let rr(s, size: 11pt) = text(font: "DejaVu Sans Mono", size: size, s)

// A labelled box inside a cetz canvas.
#let node(c, p0, p1, label, tint: none, size: 11pt, weight: "bold") = {
  import cetz.draw: *
  rect(p0, p1, fill: if tint == none { c.lighten(88%) } else { tint }, stroke: 0.9pt + c, radius: 2pt)
  content(((p0.at(0) + p1.at(0)) / 2, (p0.at(1) + p1.at(1)) / 2), text(size: size, weight: weight, label))
}

#part-cover(3, presenter: presenters.at(2), topics: (
  [The replicated log and the `ConsensusEngine` interface],
  [VR, Tendermint, Narwhal and HotStuff: how each one agrees and which faults it covers],
))

// ---- 1. The log and the interface ----------------------------------------------------------------
#slide[One replicated log, four interchangeable engines][
  // src: docs/arquitectura.md §3, §4, §5; docs/maquina-estados.md §1, §3, §6; docs/decisiones.md D-3, D-5, D-12;
  //      mainserver-java/.../consensus/ConsensusEngine.java, node/Main.java (--algorithm), node/Applier.java
  #grid(columns: (1.12fr, 1fr), column-gutter: 16pt,
    [
      - *Only the order of the log is agreed* (D-3): not frames, images or weights.
      - Each entry carries `origin + seq`: a repeat changes nothing.
      - *Deterministic* state machine: same entries in the same order give the same state, camera ownership included (D-12).
      - A hash chain over the log: same index and same hash, same history.
      #v(0.2em)
      #note[One thread per engine, one WAL writer, one applier. Raft was removed at the professor's request (D-5).]
    ],
    align(center + horizon, context {
      let c = accent()
      cetz.canvas(length: 0.9cm, {
        import cetz.draw: *
        node(c, (0.6, 9.5), (10.4, 10.6), [camera module · clients · web gateway], size: 11.5pt)
        line((5.5, 9.5), (5.5, 8.6), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        content((5.8, 9.05), rr("propose(entry)"), anchor: "west")
        rect((0, 5.0), (11, 8.6), fill: soft, stroke: 0.8pt + light, radius: 3pt)
        content((5.5, 8.15), text(size: 11.5pt, weight: "bold")[ConsensusEngine, chosen with #rr("--algorithm", size: 10.5pt)])
        for (i, (x, name)) in ((0.25, [VR]), (2.85, [Tendermint]), (5.45, [Narwhal]), (8.05, [HotStuff])).enumerate() {
          node(series-colors.at(i), (x, 5.95), (x + 2.7, 7.35), name, size: 11pt)
        }
        content((5.5, 5.45), text(size: 10.5pt, fill: muted)[start · activate · propose · state · onPeerFrame · close])
        line((5.5, 5.0), (5.5, 4.2), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        content((5.8, 4.6), rr("onCommit(i, entry)"), anchor: "west")
        content((5.2, 4.6), text(size: 11pt, fill: muted)[in order, no gaps], anchor: "east")
        node(c, (0.6, 2.9), (10.4, 4.2), [applier → state machine], size: 11.5pt)
        line((5.5, 2.9), (5.5, 2.0), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        content((5.8, 2.45), rr("EVENT"), anchor: "west")
        node(c, (0.6, 0.7), (10.4, 2.0), [watcher clients · Android and web], size: 11.5pt)
      })
    }),
  )
]

// ---- 2. VR ----------------------------------------------------------------------------------------
#slide[VR: a fixed primary per view, replaced after 1.5 s][
  // src: docs/diagramas/protocolo-vr.svg and protocolo-vr-falla.svg; mainserver-java/.../vr/VrEngine.java (primary(),
  //      vr.heartbeat 100, vr.viewchange.timeout 1500, REENVIO); docs/narwhal.md §14 (6 frames per batch);
  //      Dog docs vr.md §0, §1; diff of VrEngine.java against pc4-cocurrentes (run 14 Dec)
  #grid(columns: (1.15fr, 1fr), column-gutter: 16pt,
    [
      - Fixed primary per view: `primary(v) = ids[v mod n]`; quorum *3 of 4*.
      - `PREPARE` carries a batch; the primary plus 2 `PREPARE_OK` commit it. `COMMIT` every 100 ms is the heartbeat.
      - Primary silent for *1500 ms*: view change to the next primary, which takes the most complete log.
      - Covers one crash of 4 and restart from the WAL. *Not* Byzantine. Reused from Dog Messenger.
    ],
    [
      #align(center, sequence(
        ([Client], [Primary], [Backups ×3]),
        (
          (0, 1, rr("SUBMIT")),
          (1, 1, [WAL #rr("fsync")]),
          (1, 2, [#rr("PREPARE") (batch)]),
          (2, 2, [WAL #rr("fsync")]),
          (2, 1, rr("PREPARE_OK")),
          (1, 1, [3 of 4: commit]),
          (1, 0, rr("SUBMIT_OK")),
          (1, 2, [#rr("COMMIT") (heartbeat)]),
        ),
        spacing: 4.3, step: 0.88,
      ))
      #v(0.3em)
      #callout[*6 frames per batch*: 3 `PREPARE` + 3 `PREPARE_OK`. Next primary: `ids[(v+1) mod 4]`.]
    ],
  )
]

// ---- 3. Tendermint --------------------------------------------------------------------------------
#slide[Tendermint: a rotating proposer and three voting steps][
  // src: docs/diagramas/protocolo-tendermint.svg, protocolo-tendermint-falla.svg; mainserver-java/.../tendermint/
  //      TendermintEngine.java (proposer(), q, d, timeouts); Dog docs tendermint.md §0, §14; docs/decisiones.md D-22;
  //      diff against pc4-cocurrentes (run 14 Dec)
  #grid(columns: (1.1fr, 1fr), column-gutter: 16pt,
    [
      - Rotating proposer: `proposer(h, r) = ids[(h + r) mod n]`. Each height decides one *block*: propose → prevote → precommit.
      - Quorum of 3; any node accepts `SUBMIT`.
      - Proposer silent for 1000 ms: prevote `nil`, next round, next proposer.
      - Votes and locks reach the WAL *before* they are sent.
      #v(0.1em)
      #warn([No signatures])[
        We claim safety only, and there is no Byzantine test (D-22).
      ]
    ],
    align(center + horizon, context {
      let c = accent()
      let pts = ((0, 2.2), (2.2, 2.2), (0, 0), (2.2, 0))
      cetz.canvas(length: 1.0cm, {
        import cetz.draw: *
        for (k, (name, count)) in ((rr("PROPOSAL", size: 11pt), [3 frames]), (rr("PREVOTE", size: 11pt), [12 frames]), (rr("PRECOMMIT", size: 11pt), [12 frames])).enumerate() {
          let ox = k * 4.0
          if k == 0 {
            for j in (0, 2, 3) {
              line((ox + pts.at(1).at(0), pts.at(1).at(1)), (ox + pts.at(j).at(0), pts.at(j).at(1)),
                stroke: 1.1pt + c, mark: (end: "stealth", fill: c, scale: 0.7))
            }
          } else {
            for a in range(4) {
              for b in range(a + 1, 4) {
                line((ox + pts.at(a).at(0), pts.at(a).at(1)), (ox + pts.at(b).at(0), pts.at(b).at(1)),
                  stroke: 0.9pt + c, mark: (start: "stealth", end: "stealth", fill: c, scale: 0.55))
              }
            }
          }
          for (i, (x, y)) in pts.enumerate() {
            circle((ox + x, y), radius: 0.34, fill: if k == 0 and i == 1 { c } else { white }, stroke: 1pt + c)
            content((ox + x, y), text(size: 10pt, weight: "bold", fill: if k == 0 and i == 1 { white } else { ink })[#(i + 1)])
          }
          content((ox + 1.1, -1.0), name)
          content((ox + 1.1, -1.7), text(size: 11.5pt, fill: muted)[#count])
        }
        content((5.6, 3.4), text(size: 11.5pt, fill: muted)[proposer of height 1, round 0: node 2])
      })
      v(0.5em)
      block(width: 100%, align(left, callout[
        3 matching precommits: append the block, apply it, next height. \
        *27 frames per block* (n = 4).
      ]))
    }),
  )
]

// ---- 4. Narwhal -----------------------------------------------------------------------------------
#slide[Narwhal: a DAG of vertices, ordered by a rotating anchor][
  // src: docs/narwhal.md §0, §1, §2, §5.2, §5.4, §11, §13, §14, §16; docs/diagramas/protocolo-narwhal.svg (ordered sets);
  //      mainserver-java/.../narwhal/NarwhalEngine.java (defaults)
  #grid(columns: (1.05fr, 1.15fr), column-gutter: 14pt,
    [
      - Each round every node publishes a *vertex*: its entries plus references to at least 3 vertices of the previous round.
      - Ordering is a local rule over the DAG (Bullshark): no extra messages.
      - Every 2nd round has a rotating *anchor*: 2 votes in the next round confirm it and deliver its history.
      - Dead anchor author: skipped after 1000 ms. One crash of 4, *not* Byzantine (D-22).
    ],
    [
      #align(center + horizon, context {
        let c = accent()
        let orange = series-colors.at(2)
        let X(r) = (r - 1) * 2.3
        let Y(a) = (4 - a) * 1.25
        cetz.canvas(length: 0.95cm, {
          import cetz.draw: *
          // edges: every vertex references the 4 vertices of the previous round
          for r in range(2, 6) {
            for a in range(1, 5) {
              for b in range(1, 5) {
                let vote = (r == 3 and b == 1) or (r == 5 and b == 2)
                if not vote {
                  line((X(r), Y(a)), (X(r - 1) + 1.2, Y(b)), stroke: 0.45pt + rgb("#c4cbd3"))
                }
              }
            }
          }
          for r in range(2, 6) {
            for a in range(1, 5) {
              for b in range(1, 5) {
                let vote = (r == 3 and b == 1) or (r == 5 and b == 2)
                if vote {
                  line((X(r), Y(a)), (X(r - 1) + 1.2, Y(b)), stroke: 1.3pt + orange, mark: (end: "stealth", fill: orange, scale: 0.5))
                }
              }
            }
          }
          for r in range(1, 6) {
            content((X(r) + 0.6, 4.75), text(size: 10.5pt, fill: muted)[round #r])
            for a in range(1, 5) {
              let anchor = (r == 2 and a == 1) or (r == 4 and a == 2)
              let first = r == 1 or (r == 2 and a == 1)
              let second = (r == 2 and a != 1) or r == 3 or (r == 4 and a == 2)
              let tint = if anchor { rgb("#f6dcc6") } else if first { c.lighten(78%) } else if second { c.lighten(90%) } else { white }
              rect((X(r), Y(a) - 0.33), (X(r) + 1.2, Y(a) + 0.33), fill: tint,
                stroke: (if anchor { 1.4pt + orange } else { 0.8pt + c }), radius: 2pt)
              content((X(r) + 0.6, Y(a)), text(size: 11pt, weight: "bold")[v#r\.#a])
            }
          }
          content((X(2) + 0.6, -0.95), text(size: 10.5pt, fill: orange, weight: "bold")[anchor])
          content((X(3) + 0.6, -0.95), text(size: 10.5pt, fill: muted)[votes])
          content((X(4) + 0.6, -0.95), text(size: 10.5pt, fill: orange, weight: "bold")[anchor])
          content((X(5) + 0.6, -0.95), text(size: 10.5pt, fill: muted)[votes])
        })
      })
      #v(0.1em)
      #set text(size: 13pt)
      #text(size: 11pt, fill: muted)[Orange: votes for the anchor. Darker shading: delivered when `v2.1` is confirmed; lighter: when `v4.2` is.]
      #v(-0.2em)
      #callout[
        `v2.1` confirmed: orders 1.1 1.2 1.3 1.4 2.1. \
        `v4.2` confirmed: orders 2.2 2.3 2.4 3.1 3.2 3.3 3.4 4.2. \
        *12 `VERTEX` frames per round* (n = 4).
      ]
    ],
  )
]

// ---- 5. HotStuff ----------------------------------------------------------------------------------
#slide[HotStuff: a rotating leader and three certified phases][
  // src: docs/hotstuff.md §0, §1, §2, §5.3, §6, §10, §12, §15; mainserver-java/.../hotstuff/HotStuffEngine.java
  //      (q, d, timeouts); docs/diagramas/protocolo-hotstuff.svg
  #grid(columns: (1.15fr, 1fr), column-gutter: 16pt,
    [
      - *Basic* HotStuff (not pipelined): one block per view, three vote phases. A *quorum certificate* (QC) is 3 votes.
      - `leader(v) = ids[v mod n]`: rotates after every decision and every timeout.
      - Vote only if the block extends the lock; QCs reach the WAL before the vote.
      - Leader silent for 1000 ms: `NEW_VIEW` to the next leader.
      - *24 frames per block* (n = 4), 4 round trips (Tendermint: 2).
      #v(0.1em)
      #warn([Crash faults only])[
        Without signatures a QC cannot be verified (`hotstuff.md` §0, D-22).
      ]
    ],
    align(center + horizon, sequence(
      ([Replicas ×3], [Leader]),
      (
        (0, 1, rr("NEW_VIEW(v, prepareQC)", size: 11pt)),
        (1, 0, rr("PREPARE(block)", size: 11pt)),
        (0, 1, [#rr("VOTE", size: 11pt) prepare]),
        (1, 0, rr("PRE_COMMIT(prepareQC)", size: 11pt)),
        (0, 0, [#rr("prepareQC", size: 11pt) → WAL]),
        (0, 1, [#rr("VOTE", size: 11pt) pre-commit]),
        (1, 0, rr("COMMIT(precommitQC)", size: 11pt)),
        (0, 0, [#rr("lockedQC", size: 11pt) → WAL]),
        (0, 1, [#rr("VOTE", size: 11pt) commit]),
        (1, 0, rr("DECIDE(commitQC)", size: 11pt)),
        (0, 0, [execute block, view $v+1$]),
      ),
      spacing: 5.7, step: 0.76,
    )),
  )
]
