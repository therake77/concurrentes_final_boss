// Part I — System, architecture and cameras.
// Sources: docs/arquitectura.md, docs/decisiones.md, mainserver-java/ (origin/main 57eeac1), bench/, analisis-14dic reports.
#import "theme.typ": *

// ---- local helpers (not in theme.typ) ------------------------------------------------------------
#let pend = text(fill: rgb("#c0541a"), style: "italic")[pending]

#part-cover(1, presenter: presenters.at(0), topics: (
  [What the system is: two subsystems, one interface],
  [Design principles and the anatomy of a MainServer],
  [Cameras, the detection pipeline and the camera-count sweep],
))

// ---------------------------------------------------------------------------------------------
// Slide 1. The system.
// src: docs/arquitectura.md §1, §2, §3, §10; docs/decisiones.md D-1, D-2, D-3, D-28
#slide[Two subsystems that meet at a single interface][
  #context {
    let c = accent()
    let c4 = accents.at(3)
    align(center, cetz.canvas(length: 0.96cm, {
      import cetz.draw: *
      let blk(name, x0, y0, x1, y1, title, sub: none, col: c, fill: white, sz: 12pt) = {
        rect((x0, y0), (x1, y1), name: name, radius: 4pt, fill: fill, stroke: 1.2pt + col)
        content(((x0 + x1) / 2, (y0 + y1) / 2), block(width: ((x1 - x0) - 0.3) * 0.96cm, align(center, {
          text(size: sz, weight: "bold", fill: col, title)
          if sub != none { linebreak(); text(size: sz - 2pt, fill: ink, sub) }
        })))
      }
      let arrow(a, b, both: false) = line(a, b, stroke: 1.1pt + ink,
        mark: (end: "stealth", start: if both { "stealth" } else { none }, fill: ink, scale: 0.7))
      // outside actors
      blk("cam", 0, 5.0, 4.6, 7.8, [IP cameras], sub: [professor's cameras and laptop webcams], fill: soft)
      blk("cli", 0, 0.4, 4.6, 3.4, [Clients], sub: [watcher, records, enrolment: Android and web], fill: soft)
      // consensus subsystem
      rect((6.0, 0), (14.4, 8.2), name: "cs", radius: 6pt, fill: c.lighten(94%), stroke: 1.4pt + c)
      content((10.2, 7.55), text(size: 14pt, weight: "bold", fill: c)[ConsensusSubsystem])
      content((10.2, 6.95), text(size: 10.5pt, fill: muted)[N #sym.times MainServer, N = 4 in the base setup])
      for (i, (x, y)) in ((6.2, 4.5), (10.3, 4.5), (6.2, 2.4), (10.3, 2.4)).enumerate() {
        blk("ms" + str(i), x, y, x + 3.9, y + 1.7, [MainServer #(i + 1)], sub: [Java + Rust detector], sz: 11.5pt)
      }
      content((10.2, 1.05), block(width: 7.6cm, align(center, text(size: 11pt, fill: ink)[replicated log \ *VR · Tendermint · Narwhal · HotStuff*])))
      // AI subsystem
      rect((17.8, 0), (22.4, 8.2), name: "ai", radius: 6pt, fill: c4.lighten(94%), stroke: 1.4pt + c4)
      content((20.1, 7.55), text(size: 14pt, weight: "bold", fill: c4)[AISubsystem])
      blk("ac1", 18.1, 5.0, 22.1, 6.7, [AIController A], sub: [Go, control plane], col: c4, sz: 11.5pt)
      blk("ac2", 18.1, 3.1, 22.1, 4.8, [AIController B], sub: [Go, active in parallel], col: c4, sz: 11.5pt)
      blk("aw", 18.1, 0.4, 22.1, 2.7, [AIWorker #sym.times n], sub: [C++: embeddings or gradients], col: c4, sz: 11.5pt)
      // links
      arrow((4.6, 6.2), (6.0, 6.2))
      arrow((4.6, 1.9), (6.0, 1.9), both: true)
      arrow((14.4, 4.1), (17.8, 4.1), both: true)
      content((16.1, 4.45), text(size: 10.5pt, weight: "bold", fill: ink)[one interface], anchor: "south")
      content((16.1, 3.75), block(width: 3.1cm, align(center, text(size: 9.5pt, fill: muted)[`EMBED`, `GET_MODEL`, `TRAIN`])), anchor: "north")
    }))
  }
  #v(0.2em)
  #callout[
    *Consensus orders exactly one thing: the log.* Cameras and clients talk only to a `MainServer`, never to the AI subsystem.
    Frames and CNN tasks are ephemeral; JPEGs and model weights are stored by SHA-256 and only the hash goes into the log.
  ]
]

// ---------------------------------------------------------------------------------------------
// Slide 2. Design principles.
// src: docs/decisiones.md D-4, D-5, D-6, D-18, D-37; docs/arquitectura.md §2.2 (column "Origen"); AGENTS.md rules
#slide[Contracts first: four rules shaped every module][
  #set text(size: 15pt)
  #grid(columns: (1.15fr, 1fr), column-gutter: 16pt,
    grid(columns: 1, row-gutter: 7pt,
      callout(title: [Frozen contracts, v1])[
        `interfaces.md` and `maquina-estados.md` fixed on 7 Dec (D-37). Hex examples go into unit tests.
      ],
      callout(title: [Native sockets only])[
        Even HTTP is hand-written: camera reader, web gateway, webcam server. No WebSocket, gRPC or queues.
      ],
      callout(title: [Standard library only])[
        No Maven, npm, crates, Go modules or OpenCV. CNNs and JNI declarations are hand-written.
      ],
      callout(title: [Local network, no internet])[
        Own router, no cloud (D-18). No container needed to run.
      ],
    ),
    [
      #text(weight: "bold", size: 15pt)[One language per concern (D-4)]
      #v(-0.1em)
      #table(columns: (auto, 1fr),
        th([Module], [Language]),
        [`MainServer`], [Java],
        [Detector], [Rust, `cdylib` loaded by JNI],
        [`AIController`], [Go],
        [`AIWorker`], [C++],
        [Webcam server], [C++ (`camara-web-cpp`)],
        [Android client], [Java, Android SDK only],
        [Web client], [JavaScript],
      )
      #v(0.2em)
      #note[Reused from Dog Messenger: wire format, VR, Tendermint, WAL, blob store, client port. New: state machine, cameras, detector, Narwhal, HotStuff, AI subsystem.]
    ],
  )
]

// ---------------------------------------------------------------------------------------------
// Slide 3. Anatomy of a MainServer (drawn from the packages of mainserver-java/src/main/java/mainserver).
// src: mainserver-java: node/Node.java (iniciarModulos), node/CamarasNodo.java, node/Applier.java, node/Wal.java,
//      node/FileServer.java, node/ClientServer.java, node/Proponedor.java, node/Latidos.java, ia/ClienteIA.java,
//      camaras/, reconocimiento/, detector/, monitor/; ports: docs/arquitectura.md §10
#slide[A MainServer is a consensus node and a camera server][
  #context {
    let c = accent()
    let (c2, c3, c4) = (accents.at(1), accents.at(2), accents.at(3))
    align(center, cetz.canvas(length: 0.98cm, {
      import cetz.draw: *
      let blk(name, x0, y0, x1, y1, title, sub: none, col: c, fill: white, sz: 11.5pt) = {
        rect((x0, y0), (x1, y1), name: name, radius: 3pt, fill: fill, stroke: 1.1pt + col)
        content(((x0 + x1) / 2, (y0 + y1) / 2), block(width: ((x1 - x0) - 0.25) * 0.98cm, align(center, {
          text(size: sz, weight: "bold", fill: col, title)
          if sub != none { linebreak(); text(size: sz - 2pt, fill: ink, sub) }
        })))
      }
      let arrow(a, b, both: false) = line(a, b, stroke: 1pt + ink,
        mark: (end: "stealth", start: if both { "stealth" } else { none }, fill: ink, scale: 0.65))
      let lab(p, t, anchor: "south") = content(p, text(size: 9.5pt, fill: muted, t), anchor: anchor, padding: 0.08)

      // the process
      rect((3.2, 0.9), (18.7, 7.55), name: "proc", radius: 6pt, fill: c.lighten(95%), stroke: 1.4pt + c)
      content((3.45, 7.28), anchor: "west", text(size: 12pt, weight: "bold", fill: c)[`MainServer` instance: one Java process])

      // serving strip (top)
      blk("mon", 3.45, 5.55, 8.65, 6.8, [Monitors], sub: [Swing window or console])
      blk("blob", 8.95, 5.55, 13.4, 6.8, [Blob store `:7201+`], sub: [frames, photos (SHA-256)])
      blk("port", 13.7, 5.55, 18.4, 6.8, [Client port `:7001+`], sub: [`SUBMIT`, `SUBSCRIBE`, `EVENT`])
      // edge column
      blk("camm", 3.45, 4.2, 8.65, 5.3, [Camera module], sub: [reader + processor per camera], col: c)
      blk("rec", 3.45, 2.3, 8.65, 3.95, [Recognition], sub: [gallery, filter, `DETECTION`], col: c)
      blk("aic", 3.45, 1.05, 6.0, 2.0, [AI client], sub: [`EMBED`], col: c4, sz: 11pt)
      blk("det", 6.2, 1.05, 8.65, 2.0, [Detector], sub: [Rust via JNI], col: c2, sz: 11pt)
      // ordering row
      blk("prop", 8.95, 2.3, 11.05, 3.95, [Proposer], sub: [retries], col: c)
      blk("eng", 11.35, 2.3, 15.5, 3.95, [ConsensusEngine], sub: [VR, Tendermint, Narwhal, HotStuff], col: c3)
      blk("app", 15.8, 2.3, 18.4, 3.95, [Applier], sub: [single thread], col: c3)
      blk("wal", 8.95, 1.05, 11.05, 2.0, [WAL], sub: [one writer], col: c3, sz: 11pt)
      // outside actors
      blk("xcam", 0, 4.2, 2.7, 5.3, [IP cameras], fill: soft, sz: 10.5pt)
      blk("xai", 0, 1.05, 2.7, 2.0, [AIController], fill: soft, col: c4, sz: 10.5pt)
      blk("xcli", 19.4, 5.55, 22.4, 6.8, [Clients], sub: [Android, web], fill: soft, sz: 10.5pt)
      blk("xpeer", 10.6, -0.3, 16.1, 0.5, [other `MainServer` instances], fill: soft, col: c3, sz: 10.5pt)
      // links
      arrow((2.7, 4.75), (3.45, 4.75))
      arrow((2.7, 1.5), (3.45, 1.5), both: true)
      arrow((6.05, 4.2), (6.05, 3.95))
      arrow((4.7, 2.3), (4.7, 2.0), both: true)
      arrow((7.4, 2.3), (7.4, 2.0), both: true)
      arrow((8.65, 3.12), (8.95, 3.12))
      arrow((11.05, 3.12), (11.35, 3.12))
      arrow((15.5, 3.12), (15.8, 3.12))
      arrow((12.0, 2.3), (11.0, 2.0))
      arrow((17.1, 3.95), (17.1, 5.55))
      lab((17.2, 4.7), [`EVENT`], anchor: "west")
      arrow((13.6, 2.3), (13.6, 0.5), both: true)
      lab((13.7, 1.45), [consensus port `:7101+`], anchor: "west")
      arrow((18.4, 6.17), (19.4, 6.17), both: true)
    }))
  }
  #v(0.15em)
  #note[Threads: two per camera plus one watchdog; one applier thread (the only writer of the state machine); one WAL writer. The camera pipeline reads volatile copies of the detector and the gallery, so it never takes the state-machine lock per frame.]
]

// ---------------------------------------------------------------------------------------------
// Slide 4. Detection pipeline.
// src: docs/arquitectura.md §6, §11; mainserver-java: camaras/Camara.java, camaras/ColaFrames.java, camaras/ImagenGris.java,
//      reconocimiento/Reconocimiento.java, FiltroTemporal.java, Galeria.java, node/Proponedor.java, ia/ClienteIA.java;
//      config defaults: mainserver-java/ejemplo.properties
#slide[From a camera frame to one committed `DETECTION`][
  #context {
    let c = accent()
    let col(k) = (c, c, accents.at(1), accents.at(3), c, c, c, c, accents.at(2)).at(k)
    let card(k, title, body) = block(width: 100%, height: 100%, inset: (x: 8pt, y: 6pt), radius: 4pt,
      fill: col(k).lighten(93%), stroke: (left: 3pt + col(k)), {
        text(size: 12.5pt, weight: "bold", fill: col(k))[#(k + 1)  #title]
        v(-0.25em)
        text(size: 11.5pt, body)
      })
    let arr = align(center + horizon, text(size: 16pt, fill: muted)[#sym.arrow.r])
    grid(columns: (1fr, 14pt, 1fr, 14pt, 1fr), rows: (2.75cm, 2.75cm, 2.75cm), column-gutter: 3pt, row-gutter: 9pt,
      card(0, [Read and sample])[Reader thread pulls MJPEG or JPEG snapshots with a hand-written HTTP client; keeps 3 fps; queue of 2, the oldest frame is dropped.],
      arr,
      card(1, [Decode to gray])[Process thread: `javax.imageio` JPEG decode, BT.601 luma, 8-bit gray.],
      arr,
      card(2, [Detect])[Rust CNN over the whole frame: boxes with score at least 0.86 and a 64#sym.times 64 crop per face, at most 32 per frame.],
      card(3, [`EMBED`])[Crops go to an AIController: a 128-d vector each. 1 s per attempt, one retry on the other controller, 1.5 s in total; `BUSY` drops the frame.],
      arr,
      card(4, [Compare])[Cosine similarity against one prototype per person; the best above the threshold wins, else unknown. Threshold 0.40 for the official model (D-38).],
      arr,
      card(5, [Temporal filter])[2 of the last 3 frames; one event per camera and person; silent while visible, again after 15 s away. Test mode (D-15) skips it.],
      card(6, [Store the frame])[JPEG goes to the quorum blob store (in the background; the camera thread moves on to the next frame).],
      arr,
      card(7, [Propose `DETECTION`])[Camera, time, model version, frame hash, boxes, person, similarity; idempotency key; resent every 3 s for up to 30 s.],
      arr,
      card(8, [Commit and show])[Applied in the same order on every instance. Clients receive `EVENT` and fetch the frame by its hash.],
    )
  }
  #v(0.2em)
  #text(size: 10pt, fill: muted)[Colour: blue = camera module (Part I), green = detector (Part II), purple = consensus (Part III), orange = AI subsystem (Part IV). The monitor shows every processed frame with its boxes and names. Frames are lost rather than queued: a late frame is worse than a missing one.]
]

// ---------------------------------------------------------------------------------------------
// Slide 5. Camera ownership and failures.
// src: docs/decisiones.md D-12, D-26, D-28; docs/arquitectura.md §5; mainserver-java: camaras/Asignacion.java,
//      camaras/ParametrosCamaras.java (defaults), camaras/Camara.java, camaras/ModuloCamaras.java, node/Latidos.java,
//      ejemplo.properties (instancias.timeout.ms=4000); test "D-12: dueño = primera viva..." in ReconocimientoTests
#slide[Camera ownership comes from the log][
  #grid(columns: (1fr, 1.1fr), column-gutter: 14pt,
    [
      #callout[`owner(c)` is the first alive instance in `c mod N`, `(c+1) mod N`, ... Alive means alive *in the log* (`INSTANCE_DOWN`, `INSTANCE_UP`), never in the local view.]
      #v(0.1em)
      #context {
        let c = accent()
        let red = rgb("#c0541a")
        align(center, cetz.canvas(length: 0.96cm, {
          import cetz.draw: *
          let xs = (1.3, 4.0, 6.7, 9.4)
          for (i, x) in xs.enumerate() {
            let down = i == 1
            rect((x - 1.1, 3.1), (x + 1.1, 4.1), name: "i" + str(i), radius: 3pt,
              fill: if down { rgb("#fdf1e8") } else { c.lighten(88%) },
              stroke: (paint: if down { red } else { c }, thickness: 1.2pt, dash: if down { "dashed" } else { none }))
            content((x, 3.6), text(size: 11pt, weight: "bold", fill: if down { red } else { c }, [Instance #(i + 1)]))
          }
          content((4.0, 4.5), text(size: 10pt, fill: red, [down: `INSTANCE_DOWN` in the log]), anchor: "south")
          // cameras under their usual owner (N = 4): 1,5 | 2,6 | 3 | 4
          let place = ((1, 0, -0.5), (5, 0, 0.5), (2, 1, -0.5), (6, 1, 0.5), (3, 2, 0), (4, 3, 0))
          for (cam, owner, dx) in place {
            let x = xs.at(owner) + dx * 1.05
            let moved = cam == 2 or cam == 6
            rect((x - 0.45, 0.4), (x + 0.45, 1.2), name: "c" + str(cam), radius: 2pt,
              fill: if moved { rgb("#fdf1e8") } else { white }, stroke: 0.9pt + if moved { red } else { muted })
            content((x, 0.8), text(size: 10pt, weight: "bold", fill: if moved { red } else { ink }, str(cam)))
            if not moved { line((x, 1.2), (x, 3.1), stroke: 0.8pt + muted) }
          }
          // moved cameras go to the next alive instance (3)
          line("c2.north", (6.7 - 0.5, 3.1), stroke: 1.2pt + red, mark: (end: "stealth", fill: red, scale: 0.6))
          line("c6.north", (6.7 + 0.5, 3.1), stroke: 1.2pt + red, mark: (end: "stealth", fill: red, scale: 0.6))
          content((5.4, -0.2), text(size: 10pt, fill: red, [cameras 2 and 6 move to instance 3]), anchor: "north")
          content((0, 0.8), text(size: 10pt, fill: muted, [cam]), anchor: "east")
        }))
      }
      #text(size: 10.5pt, fill: muted)[Example with N = 4 and six cameras. Reassignment is recomputed every 500 ms from the state machine.]
    ],
    [
      #set text(size: 14pt)
      #table(columns: (3.3cm, 1fr), inset: (x: 6pt, y: 5pt),
        th([What fails], [How it is handled]),
        [Camera drops or sends a bad JPEG],
        [Reconnect; the wait doubles from 0.5 s to 10 s. Three failures in a row: offline.],
        [A read blocks without an error],
        [Timeouts on every socket (3 s connect, 5 s read). A watchdog restarts a reader with no progress for 20 s, or a frame stuck over 10 s.],
        [The process dies or the detector library fails],
        [Each instance pings the others every second. After 4 s of silence, any instance proposes `INSTANCE_DOWN`. A broken library makes the instance report itself down.],
      )
      #v(0.1em)
      #note[Any camera is a URL (D-28): `multipart/x-mixed-replace` is read as a continuous MJPEG stream, `image/jpeg` is polled at the sampling rate.]
    ],
  )
]

// ---------------------------------------------------------------------------------------------
// Slide 6. Camera-count sweep (D-31), measured on 17 Dec over WiFi with 4 PCs.
// src: bench/resultados/2026-12-17-wifi/camaras/{resumen.csv, puntos.csv, con-filtro/, sin-filtro/} (metricas-N.csv and
//      latencias-N.csv of each instance) and LEEME.md §3; every figure recomputed from those CSV with the formula of
//      bench/barrido/src/barrido/Resumen.java; docs/decisiones.md D-31, D-15; what cpuProceso and heapMB are:
//      mainserver-java/node/CamarasNodo.java. The filtro-2w rows of resumen.csv are wrong (0 cameras with data), the
//      recomputed values come from con-filtro/metricas-N.csv.
#slide[Scalability in c cameras: 3 fps held up to c = 12, saturated at c = 24][
  #set text(size: 13pt)
  #grid(columns: (1.1fr, 1fr), column-gutter: 16pt,
    [
      #enum(numbering: "1.", spacing: 0.45em,
        [*Emulate.* `bench/camara-sim` on PC1 serves looping 60 s sequences, recorded with three teammates' webcams (with consent), at 10 fps per camera.],
        [*Ramp.* `barrido correr` adds cameras with `CAMERA_ADD`: 15 s warm-up and a 40 s window per point. Four MainServers (VR), 2 `AIWorker`, 3 fps sampled per camera.],
        [*Record.* Each instance appends `metricas-<id>.csv` every 5 s and `latencias-<id>.csv` (frame #sym.arrow.r commit).],
        [*Summarise.* `barrido resumir`; we recomputed every figure from the CSV files.],
      )
      #v(0.1em)
      #callout(title: [Saturation point: c = 24, filter off])[
        Rule: frames per camera under 90 % of the 3 fps target, or p99 over 2 s. At c = 24 the p99 is 2 359 ms and the queue dropped 90 frames, 89 of them on instance 1, the PC that also runs the simulator; frames per camera stayed at 2.93 (97.5 %). Up to c = 12: no drops, 3.00 frames per second, p99 under 0.8 s.
      ]
    ],
    [
      #warn([Conditions and gaps], [WiFi only. Node 4 ran on a slower stand-in PC (`acecom`). The simulator shares PC1's CPU with MainServer 1. Still to run: c = 48, c = 24 with the filter, 4 `AIWorker`, killing an instance at scale: #pend])
      #v(0.2em)
      #table(columns: (auto, 1.1fr, 1.1fr, 0.9fr), align: center, inset: (x: 5pt, y: 4pt),
        th([c], [frames/s per camera (slowest)], [p50 / p99 frame #sym.arrow.r commit], [saturated]),
        [3], [3.00 (3.00)], [236 / 726 ms], [no],
        [6], [3.00 (3.00)], [226 / 369 ms], [no],
        [12], [3.00 (3.00)], [244 / 397 ms], [no],
        [24], [2.93 (2.63)], [587 / *2 359 ms*], [*yes*],
        [48], [not run], [not run], [not run],
      )
      #v(0.2em)
      #note[Filter off (D-15 test mode), 17 Dec, WiFi. With the filter on: 3.00 frames per second at c = 3, 6 and 12 (slowest 2.98), but only 0, 0 and 2 `DETECTION` in the window, so no latencies: by design. CPU of the MainServer process at c = 24: 34, 11, 21 and 39 % of each PC's cores (instances 1 to 4).]
    ],
  )
]

// ---------------------------------------------------------------------------------------------
// Slide 7. Status.
// src: own runs on a git export of origin/main 57eeac1 (CamarasTests 17/17; MainServer suites; report 01);
//      bench/resultados/2026-12-17-wifi/LEEME.md §3 and §4 (sweep and the functional run demo1; the leader-kill figures are
//      the team's note in LEEME §4, the CSV of demo1 only bound them); despliegue/arrancar.sh (java.library.path),
//      despliegue/Admin.java and cliente-web admin panel (MODEL_ACTIVATE, CAMERA_ADD); docs/decisiones.md D-38 (threshold 0.40)
#slide[Where we stand: what ran and what is still open][
  #set text(size: 13.5pt)
  #grid(columns: (1fr, 1fr), column-gutter: 16pt,
    callout(title: [Ran and passed])[
      - Camera module: 17 of 17 tests (HTTP reader, resampling, reconnect, frozen camera, watchdog). All 7 MainServer test suites pass against the real Rust library.
      - 17 Dec, WiFi, 4 PCs: the camera sweep (previous slide), and the functional run `demo1` with real webcams, the Rust detector and the AI subsystem.
      - Manual leader kill in `demo1` (VR): node 2 is leader in under 1.8 s; camera 1 is back on node 2 about 3.5 s after the crash; the restarted node 1 rebuilds from its WAL and takes its camera back in 2 s, with the same hash on all four nodes (run notes).
      - The detector library is loaded by `arrancar.sh`; `Admin.java` and the web admin panel send `MODEL_ACTIVATE` and `CAMERA_ADD`.
    ],
    warn([Not done yet], [
      - Sweep: c = 48, c = 24 with the filter, 4 `AIWorker` and killing an instance at scale were not run. The simulator shared PC1 with MainServer 1.
      - WiFi only: no run over a wired LAN. Node 4 ran on an Ubuntu stand-in PC, so no Windows PC took part in any measured run.
      - No run with the professor's cameras.
      - Threshold 0.40 (D-38) was tuned for a gallery of about 10 people; it still needs more people.
    ]),
  )
  #end-part(1)
]
