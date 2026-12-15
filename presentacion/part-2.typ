// Part II — Detector, Android and accuracy (presenter: Amir Abants Canto Gamboa).
// Every figure carries its source in a comment: `// src: <file>` or `// src: report NN` (final-externo/analisis-14dic/NN-*.md).
// Pending measurements are marked with `warn[Pending measurement]` or a `pending` cell; nothing here is synthetic.
#import "theme.typ": *

#part-cover(2, presenter: presenters.at(1), topics: (
  [A fully convolutional detector in std-only Rust (C API and JNI)],
  [Data, training and validation of the detector (D-33, D-35)],
  [The Android client (D-30): failover, enrolment and what is verified],
  [Accuracy versus gallery size n: method ready, result pending],
))

// ---- Local helpers -----------------------------------------------------------------------
// Row of boxes joined by arrows (cetz). stages: array of (title, body).
#let flow(stages, w: 3.2, h: 2.6, gap: 0.5, title-size: 11.5pt, body-size: 9.5pt) = context {
  let c = accent()
  cetz.canvas(length: 1cm, {
    import cetz.draw: *
    for (i, (title, body)) in stages.enumerate() {
      let x0 = i * (w + gap)
      rect((x0, 0), (x0 + w, h), fill: c.lighten(90%), stroke: 0.8pt + c, radius: 3pt)
      content((x0 + w / 2, h - 0.42), text(size: title-size, weight: "bold", fill: c, title))
      content((x0 + w / 2, h - 0.85), box(width: (w - 0.3) * 1cm, align(center, text(size: body-size, body))), anchor: "north")
      if i > 0 {
        line((x0 - gap + 0.04, h / 2), (x0 - 0.04, h / 2), stroke: 1pt + muted, mark: (end: "stealth", fill: muted))
      }
    }
  })
}

// A card with a coloured header, used for the three validation blocks.
#let card(head, sub, body) = context {
  let c = accent()
  block(width: 100%, stroke: 0.8pt + c, radius: 4pt, clip: true, breakable: false, {
    block(width: 100%, fill: c, inset: (x: 8pt, y: 6pt), text(fill: white, weight: "bold", size: 13pt, head))
    block(width: 100%, inset: (x: 8pt, y: 6pt), {
      text(size: 10pt, fill: muted, sub)
      v(0.3em)
      body
    })
  })
}

#let pending = text(fill: rgb("#c0541a"), style: "italic", size: 0.9em)[pending]

// ---- 1. Detector design ------------------------------------------------------------------
#slide[One convolutional pass per scale, then NMS across all scales][
  // src: detector-rust/ALGORITMO.md §1-§6; docs/interfaces.md §6.3; D-7
  #flow((
    ([Gray frame], [8-bit, up to 1920×1080. Java decodes the JPEG; Rust has no decoder]),
    ([Image pyramid], [bilinear downscale; faces from 40 px, ×1.25 per step: *12 scales* at 640×480]),
    ([Network], [conv 3×3 ×16, pool, conv 4×4 ×32, pool, dense 64, dense 2; the dense layers run as convolutions]),
    ([Score map], [softmax of class 1; a cell ≥ threshold is a candidate; stride 4; the box is the window]),
    ([NMS], [greedy over all scales together, best score first, IoU 0.3]),
    ([Crop], [square, 1.2× the box, edges replicated, bilinear to *64×64* gray]),
  ), w: 3.3, h: 3.9, gap: 0.45, title-size: 12.5pt, body-size: 10.5pt)
  #v(0.8em)
  #grid(columns: (6.6cm, 1fr), column-gutter: 20pt,
    [
      #context {
        let c = accent()
        cetz.canvas(length: 1cm, {
          import cetz.draw: *
          // Sketch of the pyramid (not to scale): the same 24×24 window on ever smaller images.
          let x = 0
          for (i, s) in (1.0, 0.72, 0.52, 0.37).enumerate() {
            let w = 1.9 * s
            let h = 1.45 * s
            rect((x, 0), (x + w, h), fill: c.lighten(88%), stroke: 0.7pt + c)
            rect((x + w * 0.35, h * 0.2), (x + w * 0.35 + 0.42, h * 0.2 + 0.42), stroke: (paint: rgb("#c0541a"), thickness: 0.9pt))
            x += w + 0.25
          }
        })
      }
      #v(-0.2em)
      #text(size: 10pt, fill: muted)[Sketch, not to scale: one fixed 24×24 window sees bigger faces on smaller images.]
    ],
    [
      #set text(size: 15pt)
      - *Why fully convolutional:* the dense layer becomes a convolution, so one pass scores every 24×24 window. No box regression, no OpenCV (D-7).
      - *Std-only Rust `cdylib`:* convolution, pooling, bilinear resize and NMS are written by hand; `Cargo.toml` has no dependencies.
      - *Threads:* bands of all scales are shared by up to 4 scoped threads (default), no locks; the result does not depend on the thread count.
      - *Cost:* about 1.1 G multiply-adds per 640×480 frame for the shipped network. // src: informe.md (partida, 1 119 M MACs) and report 01
    ],
  )
]

// ---- 2. Interface and verification --------------------------------------------------------
#slide[The Rust library matches the Java reference to the pixel][
  // src: report 01 (run 14 Dec); docs/interfaces.md §6; detector-rust/compilar.sh, tests/golden.rs, pruebas/java/.../PruebaJni.java
  #grid(columns: (1.5fr, 1fr), column-gutter: 20pt,
    [
      ```
      det_crear(pesos, n)              -> handle | NULL
      det_detectar(h, gris, w, h, umbral,
                   cajas, max, recortes) -> n ≥ 0 | < 0
      JNI: mainserver.detector.DetectorNativo
           { crear, destruir, detectar }
      ```
      #v(0.2em)
      #set text(size: 12.5pt)
      #table(columns: (auto, 1fr, auto),
        th([Layer], [What was run], [Result]),
        [Rust against the Java reference], [7 golden cases (several scales, NMS, border replication, `max_cajas`, no boxes); tolerance ±1 px and 1e-4], [*0 px* difference],
        [C API], [`prueba_api.c`, compiled with `-Werror`], [pass],
        [JNI], [`PruebaJni` under `-Xcheck:jni`; 8 threads, one handle each; golden cases through JNI], [pass],
        [Real MainServer, real library], [`DetectorTests` 6/6; `ReconocimientoTests` 10/10, including "pipeline: detector real"], [pass],
      )
      #v(0.2em)
      #text(size: 11pt, fill: muted)[Tests use small toy models; the shipped model was also checked by hand on 4 WIDER val images (2–3 boxes each, score ≥ 0.90).] // src: report 01 finding 5
    ],
    [
      // src: report 01 finding 2 (`medir`, laptop under load, indicative)
      #stat([437 ms], [per 640×480 frame: median, 1 thread, shipped model (min 374 ms)])
      #v(0.2em)
      #stat([3.5 s], [per 1920×1080 frame, same setting])
      #v(0.2em)
      #stat([8.2 → 17.8 fps], [total for 4 cameras: 1 thread, then 4 threads per call])
      #v(0.3em)
      #warn[Caveat][
        #set text(size: 11.5pt)
        One laptop under load: indicative only. At 1 thread a camera tops out near 2.3 fps against 3 fps sampled; the queue drops the oldest frame. Windows `detector.dll` is not built yet.
      ]
    ],
  )
]

// ---- 3. Data and training -----------------------------------------------------------------
#slide[The detector trains on exactly what it will see at inference][
  // src: docs/decisiones.md D-33; detector-rust/ALGORITMO.md §10; detector-rust/entrenamiento/ronda-completa.sh, Preparar.java, Entrenar.java
  #flow((
    ([WIDER FACE], [train split; research use only]),
    ([Prepare], [90/10 split by image; 24×24 gray crops; seed 42]),
    ([Round 1], [30 epochs of SGD with momentum]),
    ([Mining], [false positives of round 1 become negatives]),
    ([Round 2], [30 epochs, 4 negatives per positive]),
    ([CUBW v2], [weights file; its SHA-256 is the model id]),
  ), w: 3.3, h: 2.6, gap: 0.45, title-size: 12pt, body-size: 10.5pt)
  #v(0.5em)
  #grid(columns: (1.25fr, 1fr), column-gutter: 20pt,
    [
      #set text(size: 13.5pt)
      - *Positives:* faces ≥ 24 px, no strong blur or occlusion; square crop 1.2× the box; up to 30 000. // src: D-33
      - *Negatives:* random windows with IoU < 0.3 to every face, 3 per positive, plus one mining round (≤ 12 per image, ≤ 40 000). // src: D-33; entrenamiento/ronda-completa.sh (`--maximo 40000 --por-imagen 12`)
      - *Same pixels as inference:* the training gray equals `ImagenGris` (40 images, 35 M pixels, 0 differences) and the resize is the one in `ALGORITMO.md` §3. // src: informe.md "Comprobado"
      - *Trainer:* Java, in `detector-rust/entrenamiento`, on the class framework: SGD momentum 0.9, decay 5e-4, batch 128, data parallelism over 8 fragments, no locks. Example log: `honda`, 547 s for 30 epochs on 8 threads. // src: Entrenador.java; final-externo/modelos/ronda2-honda/registro.log
      - *Not done:* backgrounds from our own cameras (D-33 gap).
    ],
    [
      #set text(size: 12.5pt)
      #table(columns: (auto, 1fr),
        th([Format], [Layout (big-endian)]),
        [*CUBW v2*], [`CUBW`, version 2, model type, 1×24×24, `caraMínPx` 40, `factorEscala` 1.25, `nmsIoU` 0.3, layers. One file trains and infers.],
        [*CUBS v1*], [28 B header, then per sample: label `i32` + `u8` pixels.],
      )
      #v(0.3em)
      #callout(title: [Shipped model])[
        // src: mainserver-java/modelos/LEEME.md; ALGORITMO.md §9
        `c16k3,p2,c32k4,p2,f,l64,l2`: *41 346 parameters*, *165 592 B* (162 KB).
      ]
      #v(0.3em)
      #text(size: 11pt, fill: muted)[The §7.4 hex example is byte-identical in the Rust, Java, Go and C++ test suites.] // src: report 05 finding 2
    ],
  )
]

// ---- 4. Validation: three blocks, never mixed -----------------------------------------------
#slide[Detection quality: three results, each tied to its model and document][
  #set text(size: 12.5pt)
  #let cell(a, b) = [#a · #b]
  #grid(columns: (1fr, 1fr, 1fr), column-gutter: 10pt,
    card([A · PyTorch validation, 8 Dec],
      [`final-externo/validacion/informe.md`. PyTorch weights: a reference experiment (D-23), not the system's model. 100 WIDER val images at 640×480, 174 faces, one seed (±3.6 points).], {
      // src: informe.md, table "Multiescala + NMS 0,3", nets after one mining round
      table(columns: (auto, 1fr, 1fr),
        th([Net], [min 0.8], [min 0.9]),
        [`partida`], cell([66 %], [0.53]), cell([58 %], [0.17]),
        [`chica`], cell([62 %], [0.60]), cell([51 %], [0.19]),
        [`honda`], cell([64 %], [0.71]), cell([56 %], [0.30]),
      )
      text(size: 10pt, fill: muted)[Cell: faces found · false positives per image. That report recommends `chica` with min score 0.8.]
    }),
    card([B · System-trained honda, 8 Dec],
      [`final-externo/modelos/ronda2-honda/evaluacion-640x480.log`. SHA-256 5ce2a907…, 33 340 B, 8 274 parameters, trained with the repo's Java trainer. 300 WIDER val images at 640×480, 484 faces.], {
      // src: final-externo/modelos/ronda2-honda/evaluacion-640x480.log
      table(columns: (auto, 1fr),
        th([Min score], [Faces · FP/image]),
        [0.80], cell([71.9 %], [0.94]),
        [0.8635], cell([68.0 %], [0.50]),
        [0.90], cell([65.5 %], [0.36]),
        [0.95], cell([60.3 %], [0.15]),
      )
      text(size: 10pt, fill: muted)[0.8635 is the score that gives 0.5 false positives per image.]
    }),
    card([C · Shipped in the repo, 13 Dec],
      [`ALGORITMO.md` §9, `modelos/LEEME.md`, D-35. SHA-256 44c80e6a…, 165 592 B, 41 346 parameters. 500 WIDER val images at 640×480, 1 to 5 faces each.], {
      // src: detector-rust/ALGORITMO.md §9; mainserver-java/modelos/LEEME.md; D-35
      table(columns: (auto, 1fr),
        th([Min score], [Faces · FP/image]),
        [0.80], cell([73.1 %], [0.41]),
        [0.877], cell([69.2 %], [0.20]),
        [0.90], cell([67.6 %], [0.16]),
        [0.95], cell([62.4 %], [0.08]),
      )
      text(size: 10pt, fill: muted)[Hit: IoU ≥ 0.5. Nothing is measured on our cameras yet.]
    }),
  )
  #v(0.4em)
  #warn[Read with care][Different models, image sets (100, 300, 500), mining and seeds: the blocks are not comparable row by row. The team still has to fix which model and score are official; the code default is `detector.umbral` = 0.86 (D-35 range 0.85–0.9). None of the three was run through the Rust library on real images: A used PyTorch, B and C the Java reference (`medir_rust.py` was never run).]
]

// ---- 5. Android client ----------------------------------------------------------------------
#slide[The Android client keeps the table live across instance failures][
  // src: cliente-android/ (SesionVigilante.java, ModeloVigilante.java, Fotos.java, ClienteAlta.java); report 03; D-16, D-30
  #grid(columns: (1fr, 1.1fr), column-gutter: 20pt,
    [
      #set text(size: 14pt)
      === Two layers, SDK only
      - `nucleo`: pure Java (frames, session, table model, registry and enrolment clients); tested on a plain JVM.
      - `app`: the screens, Android SDK only, no AndroidX; the APK is 110 KB with only the `INTERNET` permission. // src: report 03 finding 11
      === Failover
      - One session thread is the only writer of the table; two clock threads send `PING` and probe the other instances.
      - It changes instance on a dropped connection, on silence, on a gap in indices or on a lagging instance, then repeats `SUBSCRIBE` from the last index it applied: no row lost or repeated.
      === Enrolment
      - Name plus 3 to 10 photos from the phone camera or files; the app fixes EXIF orientation, reduces to 640 px and compresses until ≤ 262 144 B, then `FILE_PUT` and `ENROLL`.
    ],
    [
      #set text(size: 13pt)
      #table(columns: (1.6fr, auto, 1.3fr),
        th([D-30 criterion], [Code], [Seen working]),
        [1. Live table: face thumbnail, name or "desconocido", camera, date and time], [`PantallaVigilante`], [Not on a phone or emulator],
        [2. Tap a row: enlarged frame with the box marked (tap to zoom)], [`PantallaDetalle`, `VistaFrame`], [Not on a phone or emulator],
        [3. Connected instance stops: continue on another, no rows lost or repeated], [`SesionVigilante`], [*Yes*, on a real 4-instance cluster],
      )
      #v(0.3em)
      #callout(title: [Unit tests])[
        *46/46* pass, including every hex example of `interfaces.md` §2.7. They run against an in-memory stand-in server, not the real one. // src: report 03 finding 2
      ]
    ],
  )
]

// ---- 6. Android against the real cluster ----------------------------------------------------
#slide[Real cluster: 10/12 cases pass with VR, 11/12 with Tendermint][
  // src: report 03 findings 3, 4, 9 and report 05 finding 7 (`./build.sh integracion vr|tendermint`, 4 JVMs on 127.0.0.1)
  #grid(columns: (1fr, 1fr), column-gutter: 20pt,
    [
      #set text(size: 13pt)
      === Passing
      - Registry, catalogue, history and subscribe; a manual entry arrives as an `EVENT` with identical bytes.
      - *Kill the connected instance during a burst of 3 000 entries:* VR switched from 1 to 2 and the table had 3 052 contiguous indices, no loss, no repeats.
      - Connected instance frozen (`SIGSTOP`): switch by silence in 1.6 s (VR) and 1.5 s (Tendermint), with shortened test timeouts (2 s of silence; the app default is 6 s). // src: IntegracionMainServer.java:225-236 (`silencio = 2000`), Plazos.java (`silencio = 6000`)
      - Camera add and remove, `ERROR 12` and `32`, `FILE_PUT` and `FILE_GET` on the 4 instances.
      - A gap of 10 500 entries answered with `ERROR 13` and recovered through `HISTORY_REQ`.
      === Failing, and why (diagnosis from the code and logs)
      - *`ENROLL` (VR and Tendermint):* the test expects `ERROR 23`, the server answers 99. That cluster has no AIController and no active detector, so the test is out of date.
      - *"New watcher takes the last 500 indices" (VR only):* first index 2610, expected 2611. The nodes append `INSTANCE_DOWN` and `INSTANCE_UP` on their own, so most likely a test race; it passed under Tendermint.
    ],
    [
      #warn[Not yet done][
        #set text(size: 14pt)
        - The UI has never run on a phone or an emulator.
        - No run with real `DETECTION` entries: the cluster tests only emit synthetic ones.
        - Enrolment never exercised end to end from the app: it needs `libdetector`, an active detector model and an embeddings model.
        - Never run against Narwhal or HotStuff; the harness only covers VR and Tendermint.
        - Build on Windows not run.
      ]
      #v(0.4em)
      #note[The enrolment failure message for "no model active yet" reads like a bug; it needs polishing.] // src: report 03 finding 6
    ],
  )
]

// ---- 7. Accuracy versus n ---------------------------------------------------------------------
#slide[Accuracy versus gallery size n: the tool is ready, the result is not][
  // src: report 04; bench/exactitud-n/LEEME.md, Evaluacion.java; D-10, D-33
  #grid(columns: (1fr, 1.1fr), column-gutter: 18pt,
    [
      #set text(size: 13pt)
      - *Question (D-10):* n is the number of people in the gallery. Gallery of n people, one prototype each (normalised mean of 5 enrolment embeddings), cosine similarity, accepted if the best one is ≥ τ, otherwise "unknown".
      - *Rates:* IC correct identification, CONF confusion, FR false rejection (IC + CONF + FR = 1), FA false acceptance, rank-1, balanced = (IC + (1 − FA)) / 2.
      - *Method:* 30 repetitions, mean ± std, nested galleries, n from 2 to 150; a quarter of the identities act as unknown. τ comes from 3 000 + 3 000 verification pairs.
      - *Data (D-33):* 200 CelebA identities × 10 photos through the detector's 64×64 crop.
      - *Tool:* `bench/exactitud-n`, JDK only, talks to the real AIController and AIWorker; 40/40 tests. A smoke run on the real controller embedded 2 000 synthetic crops with 0 failures (numbers meaningless, not reported).
      - *Caveat:* τ is calibrated on the photos it is measured on, so the figures will be slightly optimistic.
    ],
    [
      #warn[Pending measurement][
        #set text(size: 12.5pt)
        Missing inputs: CelebA on disk, the `emb-*.cubs` datasets, a trained embeddings model. Once they exist the run takes about 30 minutes.
      ]
      #v(0.3em)
      #set text(size: 11pt)
      #table(columns: (auto, 1fr, 1fr, 1fr, 1fr, 1fr, 1fr),
        align: (right, center, center, center, center, center, center),
        th([n], [IC], [CONF], [FR], [FA], [rank-1], [balanced]),
        ..for n in (2, 5, 10, 20, 50, 100, 150) { ([#n], pending, pending, pending, pending, pending, pending) },
      )
      #v(0.3em)
      #context {
        let c = accent()
        cetz.canvas(length: 1cm, {
          import cetz.draw: *
          // Empty axes: the planned figure (IC and FA against n, with ±std bars). No data is drawn.
          rect((0, 0), (9.6, 2.9), stroke: (paint: muted, dash: "dashed", thickness: 0.7pt))
          line((0.5, 0.35), (9.3, 0.35), stroke: 0.8pt + muted)
          line((0.5, 0.35), (0.5, 2.7), stroke: 0.8pt + muted)
          content((9.3, 0.12), text(size: 9pt, fill: muted)[n (2 … 150)], anchor: "east")
          content((0.62, 2.62), text(size: 9pt, fill: muted)[rate 0 … 1], anchor: "west")
          content((5, 1.55), text(size: 11pt, fill: rgb("#c0541a"), weight: "bold")[planned figure: IC and FA against n, ± std])
        })
      }
    ],
  )
]

// ---- 8. Status ------------------------------------------------------------------------------------
#slide[What is verified and what remains][
  // src: reports 01, 03, 04, 05 (14 Dec)
  #grid(columns: (1fr, 1fr), column-gutter: 18pt,
    callout(title: [Verified (run on 14 Dec)])[
      #set text(size: 14.5pt)
      - *Detector:* 7 golden cases at 0 px, C API, JNI under `-Xcheck:jni`; real MainServer tests 6/6 and 10/10 with the real library.
      - *Formats:* the CUBW v2 example is byte-identical in four test suites.
      - *Android:* 46/46 unit tests; 10/12 (VR) and 11/12 (Tendermint) on a real 4-instance cluster, failover without loss; APK builds offline.
      - *`exactitud-n`:* 40/40 tests and a smoke run on the real AIController.
    ],
    warn[Remains][
      #set text(size: 14.5pt)
      - *Detector:* config does not yet give `libdetector` and the model to a cluster started by `arrancar.sh`; Windows `detector.dll` never built; score checked on our own camera video; 437 ms per frame against 3 fps per camera; which model is official.
      - *Android:* a real phone with real `DETECTION` entries; enrolment end to end; Windows build; the APK in the zip.
      - *Accuracy versus n:* CelebA, `emb-*.cubs` and the trained embeddings model, then the run and the plot.
    ],
  )
  #end-part(2)
]
