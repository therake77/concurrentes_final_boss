// Part II — Detector, Android and accuracy (presenter: Amir Abants Canto Gamboa).
// Every figure carries its source in a comment: `// src: <file>` or `// src: report NN` (final-externo/analisis-14dic/NN-*.md).
// Anything not measured yet is said in plain words on the slide; nothing here is synthetic.
#import "theme.typ": *

#part-cover(2, presenter: presenters.at(1), topics: (
  [A fully convolutional detector in std-only Rust (C API and JNI)],
  [Data, training and validation of the detector (D-33, D-35)],
  [The Android client (D-30): failover, enrolment and what is verified],
  [Accuracy versus gallery size n: the AI team's run and its threshold],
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
  #warn[Read with care][Different models, image sets (100, 300, 500), mining and seeds: the blocks are not comparable row by row. Operating model, per D-35: block C (shipped in the repo), minimum score 0.85–0.9; the code default is 0.86, which no table measures. None of the three was run through the Rust library on real images: A used PyTorch, B and C the Java reference (`medir_rust.py` was never run).]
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
        *50/50* pass (`./build.sh test`, 17 Dec), including every hex example of `interfaces.md` §2.7. They run against an in-memory stand-in server, not the real one. // src: `./build.sh test` run on 17 Dec 2026 on commit 6d4cf12; it was 48 on 14 Dec (report 03 finding 2), and the alta commit of 17 Dec added 2
      ]
    ],
  )
]

// ---- 6. Android against the real cluster ----------------------------------------------------
#slide[Real cluster: 15 of 15 cases pass with each of the four algorithms][
  // src: `./build.sh integracion` run on 17 Dec 2026, no failures: VR, Tendermint, Narwhal and HotStuff, 4 JVMs on 127.0.0.1 each; 61 cases in all (60 against MainServer, 1 against the development server). Indices and times vary a little between runs (an earlier run that day gave 3 026 to 3 058 indices); the figures below are from the run that printed "OK: 61 casos".
  #grid(columns: (1fr, 1fr), column-gutter: 20pt,
    [
      #set text(size: 13pt)
      === Passing, with every algorithm
      - Registry, catalogue, history and subscribe; a manual entry arrives as an `EVENT` with identical bytes.
      - *Kill the connected instance during a burst of 3 000 entries:* the client moves to another instance and the table has 3 056 to 3 060 contiguous indices (depending on the algorithm), no loss, no repeats.
      - *Connected instance frozen (`SIGSTOP`):* the client is on another instance after 1.8 to 2.0 s, with shortened test timeouts (2 s of silence; the app default is 6 s, not measured). // src: IntegracionMainServer.java (`silencio = 2000`), Plazos.java (`silencio = 6000`)
      - *Leader killed:* the client carries on, with no `REDIRECT` in Tendermint, Narwhal or HotStuff; 40 entries confirmed in 0.06 to 0.6 s.
      - Camera add and remove, `ERROR 12` and `32`, `FILE_PUT` and `FILE_GET` on the 4 instances; a gap of 10 500 entries answered with `ERROR 13` and recovered through `HISTORY_REQ`.
      - *Enrolment errors:* no active model (`ERROR 99`), 2 photos (`31`) and a photo nobody uploaded (`22`); each one reaches the user with an explanation.
    ],
    [
      #warn[Not yet done][
        #set text(size: 14pt)
        - The UI has never run on a phone or an emulator.
        - No run with real `DETECTION` entries: the cluster tests only emit synthetic ones.
        - Enrolment never exercised end to end from the app: it needs `libdetector`, an active detector model and an embeddings model.
        - Loopback on one PC only: nothing measured on the LAN or the WiFi.
        - Build on Windows not run.
      ]
      #v(0.4em)
      #note[On 14 Dec the same suite gave 10/12 with VR and 11/12 with Tendermint: an out-of-date `ENROLL` test, now fixed, and one VR case that did not fail again in this run.] // src: report 03 findings 3, 4, 9; the 17 Dec run
    ],
  )
]

// ---- 7. Accuracy versus n ---------------------------------------------------------------------
// Data: aicontroller-go/modelos/entrega/detalles.zip, evaluacion/ampliado-5000/ (model emb-v1-ampliado-5000, SHA-256 0e020603…;
// dataset SHA-256 472bd63e…, 200 unseen CelebA identities × 10 photos, not in the repo because of the CelebA licence).
// Run by the AI team with bench/exactitud-n against the real AIController (127.0.0.1) on 17 Dec 2026, 02:18 UTC; reported
// by the AI team, not reproduced by Amir. The table and the solid lines are metricas_por_n.csv (tau = 0.1931, mean and sample
// std over 30 repetitions; identical to the table in resumen.txt); the dashed lines are the tau = 0.40 rows of barrido_tau.csv.
// Values were recomputed from repeticiones.csv and barrido_tau.csv (max difference 5e-7) and rounded half-up to 0.1.
#let acc = (
  // (n, IC, CONF, FR, FA, rank-1, balanced), each (mean, std) in % of probes
  (2, (96.0, 7.2), (1.3, 4.3), (2.7, 5.8), (21.3, 4.2), (97.7, 5.7), (87.3, 4.0)),
  (5, (94.7, 5.2), (3.3, 4.1), (2.0, 2.9), (43.9, 4.9), (95.7, 3.9), (75.4, 4.0)),
  (10, (91.9, 4.2), (6.3, 4.0), (1.7, 1.6), (68.8, 4.4), (92.7, 3.9), (61.6, 3.1)),
  (20, (89.1, 3.3), (10.2, 3.2), (0.7, 0.8), (89.4, 2.8), (89.2, 3.3), (49.8, 1.8)),
  (50, (84.3, 2.3), (15.7, 2.2), (0.0, 0.1), (99.3, 0.6), (84.3, 2.3), (42.5, 1.1)),
  (100, (79.3, 1.7), (20.7, 1.7), (0.0, 0.0), (100.0, 0.1), (79.3, 1.7), (39.7, 0.8)),
  (150, (76.5, 1.6), (23.5, 1.6), (0.0, 0.0), (100.0, 0.0), (76.5, 1.6), (38.3, 0.8)),
)
// tau = 0.40, the official threshold (D-38), from barrido_tau.csv: (n, IC, FA) in %
#let oficial = (
  (2, 78.3, 1.9), (5, 79.2, 4.3), (10, 79.5, 9.1), (20, 78.4, 15.6), (50, 77.1, 33.1), (100, 74.8, 49.5), (150, 73.3, 60.4),
)

// One decimal always ("2.0", not "2").
#let d1(x) = { let t = str(calc.round(x, digits: 1)); if t.contains(".") { t } else { t + ".0" } }

// IC and FA against n (categorical axis). Solid: tau = 0.1931 with ±std bars; dashed: tau = 0.40.
#let acc-chart(w: 10.6, h: 3.7) = {
  let ic-c = series-colors.at(1)
  let fa-c = series-colors.at(2)
  cetz.canvas(length: 1cm, {
    import cetz.draw: *
    let x0 = 0.95
    let X(i) = x0 + 0.3 + i * (w - x0 - 0.6) / 6
    let Y(v) = v / 100 * h
    for v in (0, 25, 50, 75, 100) {
      line((x0, Y(v)), (w, Y(v)), stroke: 0.4pt + light)
      content((x0 - 0.12, Y(v)), text(size: 8.5pt, fill: muted)[#v %], anchor: "east")
    }
    for (i, r) in acc.enumerate() {
      content((X(i), -0.12), text(size: 9pt, fill: muted)[#r.at(0)], anchor: "north")
    }
    content((x0 + (w - x0) / 2, -0.68), text(size: 9pt, fill: muted)[n, people in the gallery], anchor: "north")
    // tau = 0.40 (official): dashed, hollow markers
    line(..oficial.enumerate().map(((i, r)) => (X(i), Y(r.at(1)))), stroke: (paint: ic-c, thickness: 1.1pt, dash: "dashed"))
    line(..oficial.enumerate().map(((i, r)) => (X(i), Y(r.at(2)))), stroke: (paint: fa-c, thickness: 1.1pt, dash: "dashed"))
    for (i, r) in oficial.enumerate() {
      circle((X(i), Y(r.at(1))), radius: 0.075, fill: white, stroke: 0.9pt + ic-c)
      circle((X(i), Y(r.at(2))), radius: 0.075, fill: white, stroke: 0.9pt + fa-c)
    }
    // tau = 0.1931 (from pairs): solid, with ±std
    for (k, c) in ((1, ic-c), (4, fa-c)) {
      line(..acc.enumerate().map(((i, r)) => (X(i), Y(r.at(k).at(0)))), stroke: 1.5pt + c)
      for (i, r) in acc.enumerate() {
        let (m, s) = r.at(k)
        let lo = calc.max(m - s, 0)
        let hi = calc.min(m + s, 100)
        line((X(i), Y(lo)), (X(i), Y(hi)), stroke: 0.8pt + c)
        line((X(i) - 0.07, Y(lo)), (X(i) + 0.07, Y(lo)), stroke: 0.8pt + c)
        line((X(i) - 0.07, Y(hi)), (X(i) + 0.07, Y(hi)), stroke: 0.8pt + c)
        circle((X(i), Y(m)), radius: 0.075, fill: c, stroke: none)
      }
    }
  })
}

#slide[Accuracy versus n: a threshold taken from pairs lets strangers in][
  #grid(columns: (1fr, 1.2fr), column-gutter: 16pt,
    [
      #set text(size: 11.5pt)
      - *n* is the number of people in the gallery (D-10): one prototype each (mean of 5 enrolment embeddings), cosine similarity, accepted if the best one is ≥ τ, otherwise "unknown".
      - *Run:* 30 repetitions, nested galleries; 50 of the 200 identities act as strangers (500 probes). τ = 0.1931 comes from 3 000 + 3 000 verification pairs.
      - *Who and what:* run by the AI team with `bench/exactitud-n` on the real AIController (loopback), 17 Dec: *reported by the AI team, not reproduced by me.* Model `emb-v1-ampliado-5000`, the official one (D-38); data: 200 unseen CelebA identities × 10 photos (not in the repo: licence).
      #v(0.1em)
      #acc-chart()
      #v(-0.1em)
      #context {
        let ic-c = series-colors.at(1)
        let fa-c = series-colors.at(2)
        let key(c, dash) = box(baseline: 15%, line(length: 0.75cm, stroke: (paint: c, thickness: 1.4pt, dash: dash)))
        set text(size: 9pt, fill: muted)
        [#key(ic-c, none) IC, τ = 0.1931 (mean ± std) #h(0.6em) #key(fa-c, none) FA, same \
         #key(ic-c, "dashed") IC, τ = 0.40 (official, mean) #h(0.6em) #key(fa-c, "dashed") FA, same]
      }
    ],
    [
      #set text(size: 10.5pt)
      #table(columns: (auto, 1fr, 1fr, 1fr, 1fr, 1fr, 1fr), inset: (x: 3pt, y: 3.4pt),
        align: (right, center, center, center, center, center, center),
        th([n], [IC], [CONF], [FR], [FA], [rank-1], [balanced]),
        ..for r in acc { ([#r.at(0)], ..r.slice(1).map(c => [#d1(c.at(0)) ± #d1(c.at(1))])) },
      )
      #v(-0.15em)
      #text(size: 8.5pt, fill: muted)[% of probes, mean ± std, τ = 0.1931 (pairs). IC + CONF + FR = 100 %. Source: `aicontroller-go/modelos/entrega/detalles.zip`, `evaluacion/ampliado-5000/metricas_por_n.csv`.]
      #v(0.1em)
      #warn[τ from pairs is not usable on a gallery][
        #set text(size: 11.5pt)
        It compares photo with photo; a gallery gives each probe n chances. FA is *68.8 %* at n = 10 and *99.3 %* at n = 50. The official *τ = 0.40* gives IC 79.5 % and FA 9.1 % at n = 10, but FA still grows with n: 15.6 % at n = 20, 60.4 % at n = 150. Both thresholds were chosen on the data they are measured on, so the figures are somewhat optimistic. Nothing is measured on our cameras.
      ]
    ],
  )
]

// ---- 8. Status ------------------------------------------------------------------------------------
#slide[What is verified and what remains][
  // src: `./compilar.sh test` (detector-rust), `./build.sh test` and `./build.sh integracion` (cliente-android), `./compilar.sh pruebas` (bench/exactitud-n), all run on 17 Dec 2026; MainServer tests 6/6 and 10/10 and the CUBW example: reports 01 and 05 (14 Dec)
  #grid(columns: (1fr, 1fr), column-gutter: 18pt,
    callout(title: [Verified (14 and 17 Dec)])[
      #set text(size: 14.5pt)
      - *Detector:* 29 Rust tests, 7 golden cases at 0 px, C API, JNI under `-Xcheck:jni` (17 Dec); real MainServer tests 6/6 and 10/10 with the real library (14 Dec).
      - *Formats:* the CUBW v2 example is byte-identical in four test suites.
      - *Android:* 50/50 unit tests; 15/15 cases with each of the four algorithms on a real 4-instance cluster, failover without loss.
      - *`exactitud-n`:* 59/59 tests; the AI team's curve: at n = 10 with τ = 0.40, 79.5 % identified and 9.1 % of strangers accepted.
    ],
    warn[Remains][
      #set text(size: 14.5pt)
      - *Detector:* Windows `detector.dll` never built; score checked on our own camera video; 437 ms per frame against 3 fps per camera (one laptop, indicative); the default score 0.86 has no figure.
      - *Android:* a real phone with real `DETECTION` entries; enrolment end to end; Windows build; the APK in the zip.
      - *Accuracy versus n:* the curve is the AI team's run, not reproduced here; both thresholds were chosen on the data they are measured on, and nothing is measured on our cameras.
    ],
  )
  #end-part(2)
]
