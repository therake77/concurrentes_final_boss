// Speaker script, part 1 (Ángel Aarón Flores Alberca): System, architecture and cameras. Exports `slides`: array of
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
    "One detection, from frame to log. A reader thread keeps 3 frames per second, in a queue of 2 that drops the oldest frame. The Rust detector returns boxes scoring at least 0.86, with a 64 by 64 crop per face. An AIController turns each crop into a 128-dimension vector, with 1 second per attempt and a retry on the other controller. Cosine similarity names the person; the 0.5 threshold is a placeholder. A filter keeps 2 of the last 3 frames, and registers a person again only after 15 seconds away."),

  ("5", [Camera ownership comes from the log],
    "Camera ownership comes from the log. The owner of camera c is the first alive instance in c modulo N, then c plus 1; alive means alive in the log. In the example, instance 2 goes down, and cameras 2 and 6 move to instance 3. A dropped camera is reconnected with a doubling wait, and a watchdog restarts a reader stuck for 20 seconds. After 4 seconds of silence, any instance proposes the down entry."),

  ("6", [Scalability in c cameras: the method is ready, the numbers are not],
    "Scalability in c cameras. We have no c physical cameras, so a simulator serves them. The sweep goes up through c of 3, 6, 12, 24 and 48. Saturation is the first c where frames per camera fall below 90 percent of the 3 frames per second target, or the 99th percentile latency passes 2 seconds. No sweep has been run: every cell is pending, and the results come from the final run. One bound we know: the detector shipped in the repository took about 437 milliseconds per frame on one thread, a loaded-laptop figure: about 2.3 frames per second."),

  ("7", [Where we stand: what ran and what is still open],
    "What has run: the camera module, 17 of 17 tests; all 7 MainServer suites; and a VR smoke test, with a fake controller and camera, where killing instance 1 moves its camera to instance 2. Still open: no trained embeddings model, so frame to name has only run with a fake controller. The detector is not wired into the start script. No deployed tool sends the model-activate message, and only the sweep tool sends the camera-add message: a cluster cannot activate a model or register cameras without a helper. No real cameras or Windows yet. Amir now opens the detector box, then Android and accuracy."),
)

#let opening = [
  *Opening (title slide and agenda), given by the first presenter.* \
  *Title slide.* "Hello, everyone. We are the CC4P1 team: Aarón, Amir, Jarem and Estalin. We built a distributed face-recognition system. IP cameras watch a place, neural networks that we wrote from scratch recognise the faces, and a replicated log with four consensus algorithms keeps one ordered record of who was seen, by which camera and when, even if a machine fails." \
  *Agenda.* "We present in four parts. In part one, I explain the system, the architecture and the cameras. In part two, Amir presents the detector, the Android client and accuracy. In part three, Jarem presents consensus. And in part four, Estalin presents the AI subsystem, the benchmarks and our conclusions. In every part, we say plainly what has run and what is still to be measured."
]
