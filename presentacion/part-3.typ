// Part III — Consensus (presenter: Jarem Alexssander Villalobos Palomino).
// Sources are noted next to each figure: repo paths are relative to the `concurrentes_final_boss` checkout on main
// (57eeac1); "report NN" = final-externo/analisis-14dic/NN-*.md; "run 14 Dec" = executed while preparing this deck
// (summarised in notas-3.md). Pending measurements and open points: notas-3.md.
#import "theme.typ": *

// ---- local helpers (not in theme.typ) ------------------------------------------------------------
#let pend = text(fill: rgb("#c0541a"), style: "italic")[pending]
// Table header cell in the colour of an algorithm (VR, Tendermint, Narwhal, HotStuff are always in this order).
#let h(i, name) = text(fill: series-colors.at(i))[#name]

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
  [VR, Tendermint, Narwhal and HotStuff: mechanism and faults covered],
  [How the four were verified, and the consensus benchmark (D-20)],
  [The web watcher client (D-30)],
))

// ---- 1. The log and the interface ----------------------------------------------------------------
#slide[One replicated log, four interchangeable engines][
  // src: docs/arquitectura.md §3, §4, §5; docs/maquina-estados.md §1, §3, §6; docs/decisiones.md D-3, D-5, D-12;
  //      mainserver-java/.../consensus/ConsensusEngine.java, node/Main.java (--algorithm), node/Applier.java
  #grid(columns: (1.12fr, 1fr), column-gutter: 16pt,
    [
      - *Only the order of the log is agreed* (D-3). Frames, CNN work, images and weights are not.
      - Nine entry types: `DETECTION`, `MANUAL_ENTRY`, `PERSON_ADD`, `MODEL_ACTIVE`, `CAMERA_ADD`/`REMOVE`, `INSTANCE_DOWN`/`UP`, `TRAIN_REQUEST`.
      - Envelope: type, `origin`, `seq`, body. `origin + seq` is the idempotency key: a repeat answers `DUPLICADO` and changes nothing.
      - The state machine is *deterministic*: same entries, same order, same state. Even camera ownership (`INSTANCE_DOWN`/`UP`, D-12) is read from the log.
      - `hashHistorial`: $h_i = "SHA-256"(h_(i-1) bar.v.double i bar.v.double e_i)$. Same index and same hash means the same history.
      #v(0.2em)
      #note[Threads: one event-loop thread per engine (no locks), one WAL writer, one applier. Raft is not implemented: removed at the professor's request (D-5).]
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
      - `primary(v) = ids[v mod n]`; quorum *3 of 4* (majority).
      - Normal path: `PREPARE` carries a batch; backups answer `PREPARE_OK` ("I have everything up to `op`"); the primary plus 2 acks commit. `COMMIT` every 100 ms keeps backups informed.
      - Primary silent for *1500 ms* (fixed, no randomness): `START_VIEW_CHANGE` → `DO_VIEW_CHANGE` to the next primary → `START_VIEW`. It fetches the best log with `GET_STATE`.
      - Covers one crashed node of 4, restart from the WAL, lost frames. *Not* Byzantine.
      - Reused from Dog Messenger. One change here: `REENVIO` lets a backup hand its own entries (`DETECTION`, `INSTANCE_DOWN`) to the primary.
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
      - No fixed leader: `proposer(h, r) = ids[(h + r) mod n]`. Each height decides a *block*: propose → prevote → precommit.
      - Quorum $q = 3$; weak threshold $d = 2$ (at least 1 honest).
      - Any node accepts `SUBMIT` and shares it with `TX`; no `REDIRECT`.
      - Proposer silent for 1000 ms (+500 per round): prevote `nil`, next round, next proposer. A dead node costs one timeout every 4th height.
      - Votes and locks reach the WAL *before* they are sent.
      #v(0.1em)
      #warn([No signatures])[
        One lying node cannot split the log (quorums of 3 share an honest node); liveness against selective votes is not guaranteed. No Byzantine test here (D-22).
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
        *27 frames per block* (n = 4), plus 3 `TX` per entry.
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
      - *Disseminate*: each round every node publishes a vertex: its entries plus references to at least 3 vertices of the previous round.
      - *Order*: a local rule over the DAG (Bullshark); no extra messages.
      - Every 2nd round has a rotating *anchor*. Two of the next round's vertices referencing it ($f + 1$) confirm it, and its history is delivered by (round, author).
      - No random coin, signatures or certificates: WAL plus `FETCH` keep vertices available.
      - Dead anchor author: wait 1000 ms, skip it; the next anchor orders its history.
      - One crash of 4. *Not* Byzantine (D-22).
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
      - *Basic* HotStuff (not pipelined): one block per view, three vote phases. A *quorum certificate* (QC) is the list of $q = 3$ voters.
      - `leader(v) = ids[v mod n]`: rotates after every decision and every timeout.
      - `safeNode`: vote only if the block extends the lock or its QC is newer. QCs reach the WAL before the vote.
      - Leader silent for 1000 ms (+500 per expiry): view #box[$v+1$], everyone sends `NEW_VIEW` with its highest `prepareQC`; the new leader extends it.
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

// ---- 6. Comparison --------------------------------------------------------------------------------
#slide[Same log, different costs: the four side by side][
  // src: docs/narwhal.md §14, docs/hotstuff.md §12, docs/diagramas/protocolo-{vr,tendermint}.svg (frame counts, n = 4);
  //      engine defaults in mainserver-java/.../{vr,tendermint,narwhal,hotstuff}/*Engine.java; docs/decisiones.md D-5, D-22;
  //      origin from the diff against pc4-cocurrentes (run 14 Dec)
  #set text(size: 13.5pt)
  #table(columns: (auto, 1fr, 1fr, 1fr, 1fr),
    th([], h(0, [VR]), h(1, [Tendermint]), h(2, [Narwhal]), h(3, [HotStuff])),
    [*Family* (D-5)], [CFT], [BFT], [DAG, Bullshark order], [extra, basic HotStuff],
    [*Who orders*], [fixed primary per view: `ids[v mod 4]`], [proposer rotates: `ids[(h + r) mod 4]`],
      [all publish; anchor rotates every 2 rounds], [leader rotates per view: `ids[v mod 4]`],
    [*Frames, n = 4*], [6 per batch], [27 per block + 3 `TX`], [12 per round; 3 per ordered vertex], [24 per block + 3 `TX`],
    [*Message steps*], [1 round trip], [propose + 2 all-to-all votes], [2 to 4 rounds], [4 round trips],
    [*Leader dies*], [view change after 1500 ms, fixed], [next round after 1000 ms (+500 per round)],
      [wait 1000 ms for the dead anchor, then next anchor], [next view after 1000 ms (+500 per expiry)],
    [*Faults covered here*], [1 crash of 4], [built for 1 Byzantine, unsigned; not tested here], [1 crash of 4 (D-22)], [1 crash of 4 (D-22)],
    [*Origin*], [Dog Messenger + `REENVIO`], [Dog Messenger, unchanged], [new, written for this project], [new, written for this project],
    [*Own tests*], [wire and WAL vectors (2)], [wire and WAL vectors (3)], [14, incl. in-memory cluster], [7, incl. safety and view change],
  )
  #v(0.1em)
  #note[Frame counts are the specified counts, not measurements (the measured frames per commit are on slide 8); the unit differs (a VR batch, a block, a Narwhal round). Timeouts are the engine defaults.]
]

// ---- 7. Verification ------------------------------------------------------------------------------
#slide[Four layers of verification, from bytes to processes][
  // src: mainserver-java/src/test/java/mainserver/nodo/{NucleoTests,VrTests,TendermintTests,NarwhalTests,HotStuffTests,ClusterSmoke}.java;
  //      docs/maquina-estados.md §7; run 17 Dec (commit 64001a1, same counts as 14 Dec): AllTests 9/9, NodoTests 38/38,
  //      ClusterSmoke vr|tendermint|narwhal|hotstuff all "OK"; Dog deck part III (113-scenario tester)
  #grid(columns: (2.1fr, 1fr), column-gutter: 14pt,
    [
      #set text(size: 13.5pt)
      #table(columns: (auto, 1fr),
        th([Layer], [What it checks]),
        [*1 Spec vectors*], [Hex frames, WAL records, blocks, vertices and QCs copied from the docs into the unit tests (`VrTests`, `TendermintTests`, `NarwhalTests`, `HotStuffTests`).],
        [*2 State-machine kit*], [26 entries from `maquina-estados.md` §7: result codes, final `hashHistorial` `e5dd8bbb…`, `hashEstado` `7f63cecf…`; two machines fed the same entries agree.],
        [*3 Behaviour*], [Narwhal, 14 tests: 200 random arrival orders give one sequence; 4 in-memory engines agree; WAL restart; killed anchor author rejoins. HotStuff, 7: a locked node rejects a conflicting block; view change extends `highQC`; restart keeps the lock.],
        [*4 Real processes*], [`ClusterSmoke`: 4 `MainServer` processes, entries, `CAMERA_ADD`, a blob; kill the `rol 2` node, keep proposing, restart; the 4 end with the same `hashHistorial`.],
      )
    ],
    [
      #stat([38 / 38], [node tests pass (common suite 9 / 9)])
      #v(0.3em)
      #stat([4 / 4], [algorithms pass `ClusterSmoke`])
      #v(0.3em)
      #stat([26], [entries in the state-machine kit])
    ],
  )
  #v(0.2em)
  #note[VR and Tendermint are Dog Messenger's engines (tested here with wire and WAL vectors, plus layer 4); Dog's 113-scenario tester covered them there. Not verified: Windows; an independent recomputation of the kit's `hashEstado` (not done yet, `maquina-estados.md` §7 asks for it). Runs: 17 Dec, one PC, 127.0.0.1.]
]

// ---- 8. Benchmark ---------------------------------------------------------------------------------
#slide[Consensus benchmark (D-20): VR fastest, HotStuff slowest][
  // src: docs/decisiones.md D-20; bench/consenso/LEEME.md (method, CSV columns, how each column is measured);
  //      all numbers: bench/resultados/2026-12-17-wifi/consenso/resultados.csv (23 rows, WiFi, 17 Dec; the table uses the second VR run,
  //      12:32-12:34) and LEEME.md section 1 of that folder; lines of code: lineas-codigo.csv, recomputed 17 Dec with
  //      `java -cp bench/consenso/build consenso.LineasCodigo --fuente mainserver-java/src/main/java/mainserver`.
  //      Derived (not in the CSV): 14 501 / 5 007 = 2.9x, / 3 009 = 4.8x; p50 = 0.92-0.93 x (512 / throughput).
  #grid(columns: (1fr, 1.25fr), column-gutter: 14pt,
    [
      #set text(size: 15pt)
      - One *synthetic `DETECTION`* (108 B) per transaction, committed and applied: consensus without AI. 8 connections × 64 requests in flight.
      - *WiFi only*, 17 Dec, one run per cell. 4 PCs; node 4 ran on `acecom`, a slower stand-in; the load generator shared PC1 with node 1.
      - No run reached the 10 min cut (longest: 332 s): *no projections*, every number is measured.
      - VR leads at every load: at 1 000 000 it is *2.9×* Tendermint and *4.8×* HotStuff.
      - p50 is mostly queueing: 512 requests are always in flight.
      - Checker: the 19 normal runs end with the same `hashHistorial` on the 4 nodes.
    ],
    [
      #set text(size: 10.5pt)
      #table(columns: (auto, 1fr, 1fr, 1fr, 1fr),
        th([commits/s], h(0, [VR]), h(1, [Tendermint]), h(2, [Narwhal]), h(3, [HotStuff])),
        [1 000], [5 879], [3 853], [3 376], [2 327],
        [10 000], [8 374], [5 660], [3 761], [3 109],
        [100 000], [13 905], [5 498], [3 992], [3 026],
        [1 000 000], [*14 501*], [5 007], [3 836], [3 009],
        [p50 / p99 ms, 1M], [33 / 72], [94 / 239], [122 / 298], [158 / 350],
        [frames per commit, 1M], [0.26], [3.12], [0.10], [3.09],
        [leader killed: max silence ms], [1 613], [1 755], [1 150], [3 757],
      )
      #v(0.1em)
      #text(size: 9.5pt, fill: muted)[Kill: load 200 000, `kill -9` after 5 s; the checker says `sin-converger` because the dead node cannot answer. Frames include heartbeats; VR and Narwhal batch many entries per message. VR at 1 000 and 10 000: an earlier test run was faster, unexplained.]
      #v(0.1em)
      #warn([Not measured])[The wired LAN run (D-20 asks for one), bytes per commit and CPU/RAM of the remote instances (`n/d` in the tool). Networks are never mixed (D-18).]
      #v(0.1em)
      #text(size: 12pt, weight: "bold")[Lines of code per engine (measured)]
      #hbars(
        (([VR], 613, [613 · 1.00×]), ([Tendermint], 649, [649 · 1.06×]), ([Narwhal], 767, [767 · 1.25×]), ([HotStuff], 888, [888 · 1.45×])),
        width: 5.0, bar-height: 0.3)
    ],
  )
]

// ---- 9. Web client --------------------------------------------------------------------------------
#slide[Web watcher (D-30): a browser client over our own gateway][
  // src: cliente-web/LEEME.md; mainserver-java/.../pasarela/; docs/decisiones.md D-30; report 03 (parity with Android);
  //      run 17 Dec (re-run, commit 64001a1): `node --test` 91/91 (80 on 14 Dec + 11 in administracion.test.mjs, added 17 Dec),
  //      PasarelaTests 19/19, pruebas/integracion.mjs with vr, tendermint, narwhal, hotstuff: "TODO CORRECTO", indices 1..17 each once
  #grid(columns: (1fr, 1.1fr), column-gutter: 16pt,
    [
      #align(center, context {
        let c = accent()
        cetz.canvas(length: 0.9cm, {
          import cetz.draw: *
          node(c, (0, 0), (3.0, 1.7), [Browser \ JS, no libraries], size: 10.5pt)
          node(c, (4.6, 0), (7.6, 1.7), [Gateway \ Java #rr(":8080", size: 9pt)], size: 10.5pt)
          node(c, (9.2, 0), (12.2, 1.7), [MainServer \ 1 … 4], size: 10.5pt)
          line((3.0, 1.1), (4.6, 1.1), stroke: 1pt + c, mark: (end: "stealth", fill: c, scale: 0.6))
          line((4.6, 0.55), (3.0, 0.55), stroke: 1pt + c, mark: (end: "stealth", fill: c, scale: 0.6))
          line((7.6, 0.85), (9.2, 0.85), stroke: 1pt + c, mark: (start: "stealth", end: "stealth", fill: c, scale: 0.6))
          content((3.8, 2.15), text(size: 10.5pt, fill: muted)[#rr("POST", size: 10pt) up · SSE down])
          content((8.4, 2.15), text(size: 10.5pt, fill: muted)[TCP frames])
        })
      })
      #v(0.2em)
      - Binary protocol of `interfaces.md` §2 through a hand-written HTTP gateway: no WebSocket, no npm, no build step. SHA-256 is written by hand to check frames.
      - One row per detected face: thumbnail cropped in the browser, name or "desconocido", camera, date and time.
      - A click fetches the frame by hash and draws the box.
      - Failover: `SUBSCRIBE` again from the last index; rows deduplicated by index; a big gap (`ERROR 13`) is caught up with `HISTORY`.
    ],
    [
      #set text(size: 13pt)
      #table(columns: (auto, 1fr),
        th([Check], [Result, 17 Dec]),
        [`node --test`], [91 / 91: hex examples, kit entries, thumbnail crop, row model, tunnel client, session against a fake cluster (failover, gap, `ERROR 13`, frozen and lagging instance, repeated `EVENT`), admin client (cameras, models).],
        [Gateway tests], [19 / 19: path traversal 404, body limit 413, foreign `Origin` 403, tunnel limit 503, heartbeats.],
        [`integracion.mjs`], [4 nodes + gateway, kill the connected instance: indices 1 … 17, each once, with VR, Tendermint, Narwhal and HotStuff.],
      )
      #v(0.2em)
      #warn([Not verified])[
        The DOM code (`interfaz.js`) has no automated test and no recorded evidence in the repo yet. Rows from real camera detections have not reached the table: runs only send synthetic ones.
      ]
    ],
  )
  #end-part(3)
]
