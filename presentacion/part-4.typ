// Part IV — AI subsystem and benchmarks (presenter: Jose Estalin Muñoz Diaz).
// Sources are noted next to each figure: repo paths are relative to the `concurrentes_final_boss` checkout on main;
// "report NN" = final-externo/analisis-14dic/NN-*.md. Every pending measurement is listed in notas-4.md.
#import "theme.typ": *

// ---- local helpers (not in theme.typ) ------------------------------------------------------------
#let pend = todo

// A labelled box inside a cetz canvas.
#let node(c, p0, p1, label, bg: none, size: 11pt, weight: "bold") = {
  import cetz.draw: *
  rect(p0, p1, fill: if bg == none { c.lighten(88%) } else { bg }, stroke: 0.9pt + c, radius: 2pt)
  content(((p0.at(0) + p1.at(0)) / 2, (p0.at(1) + p1.at(1)) / 2), text(size: size, weight: weight, label))
}

#part-cover(4, presenter: presenters.at(3), topics: (
  [Credit-based dispatch and versioned models],
  [Neural networks written from scratch, and how they are checked],
  [Distributed training and the takeover between controllers],
  [Benchmarks, and the conclusions of the whole project],
))

// ---- 1. Architecture ----------------------------------------------------------------------------
#slide[Two controllers and n workers behind one interface][
  // src: docs/arquitectura.md §2.3, §10, §11; docs/interfaces.md §3, §4; aicontroller-go/control/{despacho,servidor}.go
  #grid(columns: (1.05fr, 1fr), column-gutter: 18pt,
    align(center + horizon, context {
      let c = accent()
      cetz.canvas(length: 1.0cm, {
        import cetz.draw: *
        node(c, (1.2, 6.6), (9.8, 7.7), [MainServer 1 … 4 · Java])
        node(c, (0, 3.9), (4.2, 5.3), [AIController A · Go])
        node(c, (6.8, 3.9), (11, 5.3), [AIController B · Go])
        line((4.2, 4.6), (6.8, 4.6), stroke: 1pt + muted, mark: (start: "stealth", end: "stealth", fill: muted))
        content((5.5, 5.15), text(size: 9.5pt, fill: muted)[blobs, `C_JOB`])
        content((5.5, 4.05), text(size: 9.5pt, fill: muted)[:7603])
        // MainServer -> both controllers
        line((3.4, 6.6), (2.4, 5.3), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        line((7.6, 6.6), (8.6, 5.3), stroke: 1pt + c, mark: (end: "stealth", fill: c))
        content((5.5, 6.0), text(size: 9.5pt, fill: muted)[:7601 `EMBED`, `TRAIN`])
        // workers register with both controllers
        for (i, x) in (0.0, 4.0, 8.0).enumerate() {
          node(c, (x, 0.2), (x + 3, 1.5), if i == 2 { [AIWorker n] } else { [AIWorker #(i + 1)] }, size: 10.5pt,
            bg: rgb("#f3e2d4"))
          line((x + 1.0, 1.5), (2.4, 3.9), stroke: 0.6pt + muted)
          line((x + 2.0, 1.5), (8.6, 3.9), stroke: 0.6pt + muted)
        }
        content((5.5, 2.75), box(fill: white, inset: 2pt, text(size: 9.5pt, fill: muted)[:7602 tasks and results]))
        content((5.5, -0.35), text(size: 9.5pt, fill: muted)[C++ · 2 credits per controller])
      })
    }),
    [
      - The subsystem sees *crops and vectors only*: no cameras, people or detections.
      - `MainServer` talks to *both* controllers; after 1 s without an answer, an `ERROR` or a dropped connection it retries on the other.
      - *Credit-based dispatch*: a worker holds at most *2 tasks* per controller (one computing, one in transit); finishing one pulls the next.
      - A task goes to the worker that has the model and the fewest tasks in flight. Waiting crops are merged into tasks of up to *16*.
      - Back-pressure: a queue of *512 crops*, then `BUSY` and the frame is dropped. A worker silent for 5 s is dropped and its tasks retried (3 attempts).
    ],
  )
]

// ---- 2. Versioned models ------------------------------------------------------------------------
#slide[A new model goes live without pausing a camera][
  // src: docs/decisiones.md D-9, D-11; docs/interfaces.md §2.6, §3, §4, §7; aicontroller-go/control/despacho.go (CargarEnTodos,
  //      descargar, PlazoDescarga 10 min); mainserver-java/.../node/Activaciones.java
  #grid(columns: (1.1fr, 1fr), column-gutter: 14pt,
    align(center + horizon, sequence(
      ([AIController], [AIWorker], [MainServer], [Log]),
      (
        (0, 1, [`W_LOAD` new, beside old]),
        (1, 0, [`W_LOADED`]),
        (0, 2, [`MODEL_READY`]),
        (2, 0, [`EMBED` of stored crops]),
        (2, 3, [`MODEL_ACTIVE` + gallery]),
        (2, 2, [all instances switch together]),
        (0, 1, [`W_UNLOAD` old, 10 min idle]),
      ),
      spacing: 3.0, step: 0.95, length: 1.0cm,
    )),
    [
      - Every `EMBED` names its model by *SHA-256*: the controller has no global "current version".
      - Training never stops recognition: the old model keeps answering while the new one trains.
      - The new file is loaded *next to* the old one. An unknown model gets `VERSION_NOT_LOADED` and `MainServer` retries in 500 ms.
      - The switch is *one log entry*: from its index every instance asks for the new model and uses the recomputed gallery.
      - Models are immutable blobs named by their SHA-256 and never deleted: the controllers replicate by asking for the ones they lack.
    ],
  )
  #v(0.2em)
  #note[Format: *CUBW v2*, one file for training and inference (header with type, 64×64 input, output layer, normalization). Status: load, retry and unload are covered by controller tests; a full swap with live cameras is Phase 2 and has not been run.]
]

// ---- 3. Networks from scratch -------------------------------------------------------------------
#slide[The networks are our own code, checked against a Java reference][
  // src: aiworker-cpp/pruebas/pruebas.cpp, pruebas_nodo.cpp; aicontroller-go tests; report 06 findings 13-14, 16;
  //      report 01 (Rust goldens). "Run 14 Dec": my own run of these suites for this deck, see notas-4.md.
  #set text(size: 14pt)
  #grid(columns: (1fr, 1fr, 1fr), column-gutter: 8pt,
    stat([13 / 13], [C++ network tests, float and double each]),
    stat([6 / 6], [AIWorker tests, two controllers included]),
    stat([29 / 29], [Go tests: AIController, storage, wire]),
  )
  #v(0.2em)
  #grid(columns: (1fr, 1fr), column-gutter: 16pt,
    [
      #table(columns: (auto, 1fr),
        th([Where], [Written by hand]),
        [*Java* (class code)], [reference: forward, backward, SGD],
        [*C++* AIWorker], [the layers and backward, threads inside a worker],
        [*Go* AIController], [architectures, Xavier init, SGD with momentum, CUBW and CUBS],
        [*Rust* detector], [forward only, fully convolutional; 7 golden cases at 0 px against Java],
      )
    ],
    [
      === Checks that pass
      - Finite differences: linear, conv, conv stride 2, full model with loss.
      - *Golden against Java*: forward (5 cases, largest logit difference 4.8·10#super[−7]) and gradients produced by the Java code.
      - 1 thread and 4 threads give the same result.
      - Same Xavier weights as Java (checked on `emb-mini`, 9 digits).
    ],
  )
  #v(0.2em)
  #warn[Known limits][The golden tests are skipped unless their reference files exist. The worker's model loader still trusts hostile CUBW files: a crafted file can crash a worker. Nothing was compiled on Windows.]
]

// ---- 4. Distributed training and takeover ------------------------------------------------------
#slide[Each batch is split across workers; B can take over from A][
  // src: docs/interfaces.md §4, §8; aicontroller-go/control/{pasos,entrenamiento,par}.go; Config defaults in control/servidor.go
  //      (SilencioPar 20 s; C_JOB every 5 s); control/entrenamiento_test.go, par_test.go (run 14 Dec: all pass)
  #set text(size: 14pt)
  #grid(columns: (0.9fr, 1.1fr), column-gutter: 14pt,
    [
      === One step: synchronous data parallelism
      + The controller sends the weights (`W_WEIGHTS`); each worker holds the whole network.
      + The batch is split in proportion to each worker's measured speed (`W_TASK_GRAD`).
      + Each worker returns the *sum* of its gradients.
      + Barrier: the controller waits for all, adds them in sub-batch order, divides by the batch size and applies SGD with momentum.
      + A worker that dies or goes silent: its sub-batch goes to another.
      #callout[Controller test with simulated workers: one killed and another mute mid-run, and the weights still match the sequential run within 10#super[−4]. With the real controller and C++ workers, 25 epochs of `emb-v1` ran on one PC; a worker killed in epoch 12 left 3 to finish it, and it rejoined.]
    ],
    [
      === Every epoch ends with a checkpoint
      #align(center, context {
        let c = accent()
        cetz.canvas(length: 0.82cm, {
          import cetz.draw: *
          content((-0.2, 3.9), text(size: 10.5pt, weight: "bold")[A], anchor: "east")
          content((-0.2, 1.1), text(size: 10.5pt, weight: "bold")[B], anchor: "east")
          line((0, 3.9), (13.4, 3.9), stroke: (paint: light, thickness: 0.6pt))
          line((0, 1.1), (13.4, 1.1), stroke: (paint: light, thickness: 0.6pt))
          for (i, x) in (0.1, 1.75, 3.4).enumerate() {
            node(c, (x, 3.5), (x + 1.5, 4.3), [epoch #(i + 1)], size: 9pt)
            line((x + 0.75, 3.5), (x + 0.75, 1.55), stroke: 0.7pt + muted, mark: (end: "stealth", fill: muted))
            rect((x + 0.4, 0.85), (x + 1.1, 1.35), fill: rgb("#f3e2d4"), stroke: 0.6pt + c)
          }
          content((2.6, 2.55), box(fill: white, inset: 1.5pt, text(size: 9pt, fill: muted)[checkpoint: weights + momentum]))
          // A stops
          line((5.3, 3.55), (5.8, 4.25), stroke: 1.3pt + rgb("#c0541a"))
          line((5.3, 4.25), (5.8, 3.55), stroke: 1.3pt + rgb("#c0541a"))
          content((5.55, 5.0), text(size: 9pt, fill: rgb("#c0541a"))[A goes silent])
          // silence bracket on B
          line((5.4, 0.45), (8.6, 0.45), stroke: 0.9pt + rgb("#c0541a"), mark: (start: "|", end: "|"))
          content((7.0, -0.15), text(size: 9pt, fill: rgb("#c0541a"))[20 s without frames])
          // B adopts
          node(c, (8.8, 0.7), (10.3, 1.5), [epoch 4], size: 9pt)
          node(c, (10.4, 0.7), (11.9, 1.5), [epoch 5], size: 9pt)
          content((10.2, 2.3), text(size: 9pt, weight: "bold", fill: c)[B adopts from the last checkpoint])
          // A returns
          line((12.2, 3.9), (13.4, 3.9), stroke: (paint: muted, dash: "dashed", thickness: 0.8pt))
          content((11.6, 4.8), text(size: 9pt, fill: muted)[A back: does not retake])
        })
      })
      #v(0.3em)
      - Each checkpoint (weights and SGD velocity) is an immutable blob, replicated to B.
      - A announces progress every 5 s (`C_JOB`). If A is silent for *20 s*, B continues from the last checkpoint.
      - Tested with both controllers in one process on loopback; not yet on two PCs.
    ],
  )
]

// ---- 5. Benchmarks ------------------------------------------------------------------------------
#slide[Benchmarks: workers speed up inference, not one-PC training][
  // src: inference: bench/resultados/2026-12-17-wifi/inferencia/inferencia.csv and its LEEME.md §2 (Wi-Fi, 4 PCs, 17 Dec).
  //      training: aicontroller-go/modelos/entrega/detalles.zip: cpu-tiempos/entrenamiento.csv, cpu-tiempos/local/*/metricas/*.csv,
  //      sistema/{entrenamiento.csv,controller.log,A/metricas/*.csv} (one PC, i7-13700, 24 threads, loopback, 16 Dec), recomputed.
  //      models: docs/decisiones.md D-38; evaluacion/*/resumen.txt of detalles.zip. D-8, D-20, D-32; bench/ia/*.go for the definitions
  //      ("s / epoch" = epoch 2, with validation and checkpoint; efficiency = speed-up / total threads).
  //      The 25- and 80-epoch columns of RESUMEN.md are projections and are left out on purpose.
  #set text(size: 12pt)
  #grid(columns: (1.08fr, 1fr), column-gutter: 12pt,
    [
      === Inference over Wi-Fi, 4 PCs (D-20)
      #table(columns: (1fr, auto, auto, auto, auto), inset: (x: 4pt, y: 3pt),
        table.header(
          table.cell(rowspan: 2, align: horizon)[*Mode*],
          table.cell(colspan: 2)[*Batch 1 · 16 in flight*], table.cell(colspan: 2)[*Batch 8 · 32 in flight*],
          [*crops/s*], [*p50 / p99 ms*], [*crops/s*], [*p50 / p99 ms*]),
        [Parallel: 1 worker], [504], [29 / 125], [909], [280 / 301],
        [Data: 2 workers], [575], [26 / 52], [1 489], [169 / 204],
        [Data: 3 workers], [581], [26 / 54], [1 995], [124 / 203],
        [Sequential: 1 thread], table.cell(colspan: 4, pend),
        [Data: 4 workers], table.cell(colspan: 4, pend),
        [Tensor (D-8)], table.cell(colspan: 4, pend),
      )
      #v(0.1em)
      #note[Workers with all their cores (16, 16, 8: PC2, PC3, PC1); closed loop, 20 s per point, one run, random crops; no `BUSY`, no failures. Batch 1: 16 ÷ 26 ms ≈ 615/s caps it, so the limit is the Wi-Fi round trip (not measured apart), not the workers. Batch 8 scales: ×1.6 with 2 workers, ×2.2 with 3.]
    ],
    [
      === Training (D-32): 1 PC, loopback, 24 threads
      #table(columns: (1fr, auto, auto, auto, auto, auto), inset: (x: 4pt, y: 3pt),
        th([Configuration], [s / epoch], [Speed-up], [Eff.], [Wait ms], [MB / step]),
        [1 worker, 1 thread], [273.9], [1.00], [1.00], [0], [1.95],
        [1 worker, 24 threads], [46.2], [5.93], [0.25], [0], [1.95],
        [2 workers × 12 thr.], [49.6], [5.52], [0.23], [8.2], [3.91],
        [4 workers × 6 thr.], [49.1], [5.58], [0.23], [25.8], [7.81],
        [1 worker/PC: 2, 4 PCs], table.cell(colspan: 5, pend),
      )
      #v(0.1em)
      #note[i7-13700, batch 128, 2 epochs per mode, one run; s / epoch is epoch 2 with validation and checkpoint; Eff. = speed-up ÷ 24 threads; Wait = barrier wait per step; MB = gradients of all workers per step. *More workers on one PC do not speed up: they share the same cores.* After 2 epochs the loss is 6.9077 to 6.9078 and accuracy is at chance in every row: these rows measure time, not accuracy.]
    ],
  )
  #v(0.1em)
  #callout(filled: true)[#text(size: 12pt)[*Which model.* The official weights come from PyTorch on a GPU, not from this trainer (D-38): 87.5 % pair accuracy on 200 unseen identities. The system's own run (4 workers × 6 threads, 25 epochs, batch 32, 25.2 min; a worker killed in epoch 12 and back later) gives 76.3 %: a flow test, not for production.]]
  #v(0.1em)
  #warn[Not measured][#text(size: 11.5pt)[Sequential and tensor inference, 4 workers, and training on 2 and 4 PCs: no run exists. Nothing ran on LAN.]]
]

// ---- 6. Conclusions -----------------------------------------------------------------------------
#let col(title, c, body) = block(width: 100%, height: 9.6cm, inset: 9pt, radius: 4pt, fill: c.lighten(92%),
  stroke: (left: 3pt + c), { text(weight: "bold", fill: c, title); v(-0.2em); body })

#slide[Conclusions: what the project shows, and what is still open][
  // src: report 05 (contracts), 01 (detector, JNI), 03 (Android), 04 (accuracy vs n), 06 (AI subsystem); docs/plan.md (demo list)
  #set text(size: 13pt)
  #grid(columns: (1fr, 1fr, 1fr), column-gutter: 10pt,
    col([Built], accents.at(3))[
      - Contracts v1 stay frozen; the CUBW v2 example is byte-identical in Rust, Java, Go and C++.
      - A Rust detector called from the Java `MainServer` through JNI.
      - Two controllers and n workers: credit dispatch, versioned models, distributed training with takeover.
      - An Android client that builds an APK offline.
    ],
    col([Verified by a run], muted)[
      - Detector: 7 golden cases at 0 px; the `MainServer` suites pass against the real library.
      - Android against real 4-JVM clusters: 15 of 15 cases with each of VR, Tendermint, Narwhal and HotStuff. Killing the connected instance in a 3 000-entry burst lost no entry.
      - AI subsystem: Go 29 of 29, C++ 13 of 13 and 6 of 6.
      - 4 C++ workers trained `emb-v1` for 25 epochs; 3 workers served 1 995 crops/s over Wi-Fi (batch 8).
    ],
    col([Still open], rgb("#c0541a"))[
      - Embeddings accuracy with our own cameras and more people: only a first webcam test (D-38).
      - No end-to-end run with real detector, controller and cameras; nothing tried on a phone; the demo list is unchecked.
      - Deployment does not yet locate the detector library and model.
      - Sequential and tensor inference, 4 workers, training on 2 and 4 PCs and every LAN run: not measured.
      - Worker model loader not hardened; nothing compiled on Windows.
    ],
  )
  #v(0.3em)
  #text(size: 13pt)[The design and its tests hold. *Closing the loop on real data and real hardware is the remaining work.*]
  #end-part(4)
]
