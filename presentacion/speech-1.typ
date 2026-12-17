// Speaker script, part 1 (Jarem Alexssander Villalobos Palomino): System, architecture and cameras. Exports `slides`: array of
// (label, title, speech), label "0" = part cover, "1".. = slides of part-1.typ in order, same titles. Also exports
// `opening` (read over the title slide and the agenda).
// Every number spoken here is on a slide of part-1.typ or of presentation.typ (checked with a script, see
// speech-notas-1.md). Numbers are written as digits so they can be compared with the slides; say them as words.
// Acronyms are written the way they are said: "J-N-I", "motion JPEG", "write-ahead log".
#let slides = (
  ("0", [Part cover],
    "Part one lays the foundations: what the system is, how a MainServer is built inside, and how cameras become entries in the log. I will say plainly what has run and what is still open."),

  ("1", [Two subsystems that meet at a single interface],
    "The system is two subsystems that meet at a single interface. Cameras and clients talk only to a MainServer, never to the AI side. The ConsensusSubsystem is N MainServers, with N equal to 4 in the base setup, running a replicated log. The AISubsystem is AIControllers A and B, in Go, and n AIWorkers, in C++. Consensus orders exactly one thing: the log. JPEGs and weights are stored by SHA-256, and only the hash enters the log."),

  ("2", [Contracts first: four rules shaped every module],
    "Four rules shaped every module. Frozen contracts: fixed on 7 December as version 1, and the rule is that their hexadecimal examples go into unit tests. Native sockets only, even for HTTP. Standard library only: no Maven, npm, crates or OpenCV. A local network, with no internet. From Dog Messenger we reused the wire format, VR, Tendermint and the log."),

  ("3", [A MainServer is a consensus node and a camera server],
    "A MainServer is one Java process: a consensus node and a camera server at once. Each camera has two threads, plus one watchdog for the module. The detector is the Rust library, called through J-N-I. Detections go through a proposer to the consensus engine, and one writer keeps the write-ahead log. One applier thread is the only writer of the state machine, and camera threads read volatile copies of the detector and the gallery, so they never take its lock per frame."),

  ("4", [From a camera frame to one committed `DETECTION`],
    "One detection, from frame to log. A reader thread keeps 3 frames per second, in a queue of 2 that drops the oldest frame. The Rust detector returns boxes scoring at least 0.86, with a 64 by 64 crop per face. An AIController turns each crop into a 128-dimension vector, with 1 second per attempt and a retry on the other controller. Cosine similarity names the person; the threshold is 0.40 for the official model. A filter keeps 2 of the last 3 frames, and registers a person again only after 15 seconds away."),

  ("5", [Camera ownership comes from the log],
    "Camera ownership comes from the log. The owner of camera c is the first alive instance in c modulo N, then c plus 1; alive means alive in the log. In the example, instance 2 goes down, and cameras 2 and 6 move to instance 3. A dropped camera is reconnected with a doubling wait, and a watchdog restarts a reader stuck for 20 seconds. After 4 seconds of silence, any instance proposes the down entry."),

  ("6", [Scalability in c cameras: 3 fps held up to c = 12, saturated at c = 24],
    "Scalability in c cameras. We have no c physical cameras, so a simulator on PC1 serves them, from webcam sequences of three teammates, recorded with consent. On 17 December, over WiFi, with four MainServers and 2 AIWorkers, we ran c of 3, 6, 12 and 24, 40 seconds each. Saturation is the first c where frames per camera fall below 90 percent of the 3 frames per second target, or the p99 passes 2 seconds. With the filter off, every c up to 12 held 3.00 frames per second, with no drops and a p99 under 0.8 seconds. At c of 24 the p99 is 2 359 milliseconds and 90 frames were dropped, 89 of them on instance 1, which shares PC1 with the simulator. So 24 is the limit of this setup. With the filter on there are almost no detections, so no latencies. Not run: c of 48, c of 24 with the filter, 4 AIWorkers, and killing an instance at scale."),

  ("7", [Where we stand: what ran and what is still open],
    "What has run: the camera module, 17 of 17 tests, and all 7 MainServer suites. On 17 December, over WiFi on 4 PCs, we ran the camera sweep and the functional run demo1, with real webcams. In its manual leader kill, node 2 became leader in under 1.8 seconds, camera 1 was back on node 2 about 3.5 seconds after the crash, and the restarted node 1 took its camera back in 2 seconds, with the same hash on all four nodes, from our run notes. Still open: the sweep gaps I listed; WiFi only, with no Windows PC in a measured run; no run with the professor's cameras. Amir now opens the detector box, then Android and accuracy."),
)

#let opening = [
  *Opening (title slide and agenda), given by the first presenter.* \
  *Title slide.* "Hello, everyone. We are the CC4P1 team: Jarem, Amir, Aarón and Estalin. We built a distributed face-recognition system. IP cameras watch a place, neural networks that we wrote from scratch recognise the faces, and a replicated log with four consensus algorithms keeps one ordered record of who was seen, by which camera and when, even if a machine fails." \
  *Agenda.* "We present in four parts. In part one, I explain the system, the architecture and the cameras. In part two, Amir presents the detector, the Android client and accuracy. In part three, Aarón presents consensus. And in part four, Estalin presents the AI subsystem, the benchmarks and our conclusions. In every part, we say plainly what has run and what is still to be measured."
]
