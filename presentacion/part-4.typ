// Part IV — AI subsystem and benchmarks (presenter: Jose Estalin Muñoz Diaz).
// Sources are noted next to each figure: repo paths are relative to the `concurrentes_final_boss` checkout on main;
// "report NN" = final-externo/analisis-14dic/NN-*.md. Every pending measurement is listed in notas-4.md.
#import "theme.typ": *

// ---- local helpers (not in theme.typ) ------------------------------------------------------------
#let pend = text(fill: rgb("#c0541a"), style: "italic")[pending]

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
      #callout[Controller test with simulated workers: one killed and another mute mid-run, and the weights still match the sequential run within 10#super[−4]. The real controller and C++ worker pair has only trained on synthetic data so far.]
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
#slide[Benchmarks: the method is ready, the multi-PC numbers are pending][
  // src: docs/decisiones.md D-8, D-20, D-32; bench/ia/{LEEME.md,main.go,inferencia.go,entrenar.go,local.go};
  //      aiworker-cpp/herramientas/tensor.cpp; report 06 "Compute needs"; report 04 finding 8.
  //      NO result file exists (no bench/ia/data/*.csv anywhere): every measurement cell is a placeholder.
  #set text(size: 14pt)
  #grid(columns: (1fr, 1.08fr), column-gutter: 14pt,
    [
      === Inference modes (D-20)
      #table(columns: (auto, 1fr, auto, auto),
        th([Mode], [Setup], [crops/s], [p50 / p99]),
        [Sequential], [1 worker, 1 thread], pend, pend,
        [Parallel], [1 worker, all threads], pend, pend,
        [Data], [2 and 4 workers], pend, pend,
        [Tensor], [filters split across nodes, barrier per layer], pend, pend,
      )
      #v(0.2em)
      #note[`bancoia inferencia` (closed loop, 16 `EMBED` in flight, 20 s) and `tensor medir`. Tensor is only a comparison (D-8).]
    ],
    [
      === Sequential vs distributed training (D-32)
      #table(columns: (1fr, auto, auto, auto),
        th([Configuration], [s / epoch], [Speed-up], [Efficiency]),
        [1 worker, 1 thread], pend, [1.00], [1.00],
        [1 worker, all threads], pend, pend, pend,
        [2 and 4 workers, 1 PC], pend, pend, pend,
        [1 worker per PC, 2 and 4 PCs], pend, pend, pend,
      )
      #v(0.2em)
      #note[Same model, weights, dataset and global batch in every row; barrier wait, bytes per step and final accuracy are also logged. LAN and Wi-Fi in separate tables.]
    ],
  )
  #v(0.2em)
  #warn[Pending measurement][No result file exists yet. The 2- and 4-PC rows and LAN versus Wi-Fi need the real network, and training needs the embeddings dataset, which is not built. An early smoke test (synthetic data, one run, loaded laptop) gave 29.6 s per epoch at 4 threads and 30.2 s at 16: a signal to check, not a result.]
]

// ---- 6. Conclusions -----------------------------------------------------------------------------
#let col(title, c, body) = block(width: 100%, height: 8.6cm, inset: 9pt, radius: 4pt, fill: c.lighten(92%),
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
      - Android against real 4-JVM clusters: 10 of 12 (VR) and 11 of 12 (Tendermint); the failures are a stale test and a test race. Killing the connected instance in a 3 000-entry burst lost no entry.
      - AI subsystem: Go 29 of 29, C++ 13 of 13 and 6 of 6.
    ],
    col([Still open], rgb("#c0541a"))[
      - No embeddings model is trained: accuracy against n has no number yet.
      - No end-to-end run with real detector, controller and cameras; nothing tried on a phone; the demo list is unchecked.
      - Deployment does not yet locate the detector library and model.
      - D-32 and inference numbers need the multi-PC network.
      - Worker model loader not hardened; nothing compiled on Windows.
    ],
  )
  #v(0.3em)
  #text(size: 13pt)[The design and its tests hold. *Closing the loop on real data and real hardware is the remaining work.*]
  #end-part(4)
]
