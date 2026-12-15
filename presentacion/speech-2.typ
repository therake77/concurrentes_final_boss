// Speaker script, part 2 (Amir): Detector, Android and accuracy. Exports `slides`: array of (label, title, speech),
// label "0" = part cover, then "1".. in the order of part-2.typ. Titles match the slide titles.
// Every number below is on a slide of part-2.typ (checked with a script); see speech-notas-2.md.
// The two detector models stay separate: block A = PyTorch validation of 8 Dec (informe.md), block B = Amir's honda
// of 8 Dec (ronda2-honda log), block C = model shipped in the repo, 13 Dec. No side is taken.

#let slides = (
  ("0", [Part cover],
    "Thank you, Aarón. You showed how a camera frame reaches the detector. I now open that box: how it works, how we checked it and trained it. Then the Android client, and last, accuracy against the size of the gallery."),

  ("1", [One convolutional pass per scale, then NMS across all scales],
    "The detector is a small neural network, written by hand in Rust, standard library only. It is fully convolutional: the dense layers run as convolutions, so one pass scores every 24 by 24 window, at 12 scales for a 640 by 480 frame. NMS merges all the scales, and each box gives a 64 by 64 gray crop. Up to 4 threads share the work, without locks."),

  ("2", [The Rust library matches the Java reference to the pixel],
    "Java calls the library through JNI. On 7 golden cases, Rust matches the Java reference with 0 pixels of difference, and JNI passes under the strict checker. The weak spot is speed: a median of 437 milliseconds per 640 by 480 frame on one thread, on one laptop under load. With 4 threads per call, 4 cameras reach 17.8 frames per second. Windows is not built yet."),

  ("3", [The detector trains on exactly what it will see at inference],
    "The training rule: the network sees what it will see at inference. 24 by 24 gray crops from WIDER FACE, with a gray conversion that matches the server's: 0 differences on 40 images. Negatives are random windows plus one mining round: the false positives of round 1 train round 2. Not done yet: backgrounds from our own cameras."),

  ("4", [Detection quality: three results, each tied to its model and document],
    "Three results, kept apart: each has its own model and document. Block A, a PyTorch reference experiment of 8 December: the partida network finds 66 % of faces with 0.53 false positives per image at minimum score 0.8, on 100 images. Block B, my honda model of 8 December: 68.0 % with 0.50 at 0.8635, on 300 images. Block C, the model shipped in the repo, 13 December: 69.2 % with 0.20 at 0.877, on 500 images. Not comparable. Which model is official is still open, and nothing is measured on our cameras."),

  ("5", [The Android client keeps the table live across instance failures],
    "The Android app has a pure-Java core, tested on a plain JVM, and the screens, with only the Android SDK. One session thread writes the table. When the connection drops, goes silent or shows a gap, it switches instance and subscribes from the last index it applied: no row lost or repeated. Of the 3 D-30 criteria, only failover has been seen working; no screen has run on a phone yet."),

  ("6", [Real cluster: 10/12 cases pass with VR, 11/12 with Tendermint],
    "On 4 MainServer processes, 10 of 12 cases pass with VR and 11 of 12 with Tendermint. We kill the connected instance during a burst of 3 000 entries: with VR the client moved from 1 to 2, with 3 052 contiguous indices, no loss, no repeats. A frozen instance is detected in 1.6 seconds with VR and 1.5 with Tendermint, using shortened test timeouts. The failures are an out-of-date test and, in VR, a likely race."),

  ("7", [Accuracy versus gallery size n: the tool is ready, the result is not],
    "Accuracy against n, the number of people in the gallery (D-10): one prototype per person, the mean of 5 enrolment embeddings; a face is accepted if its best similarity reaches a threshold. The runs use 30 repetitions, n from 2 to 150. The tool is finished, with 40 tests, but the table is empty on purpose: CelebA, the datasets and a trained model are missing. The result comes from the final run."),

  ("8", [What is verified and what remains],
    "Verified on 14 December: the detector against the reference, the CUBW example in four test suites, Android's 46 unit tests and failover, and the accuracy tool's 40 tests. Remaining: deploying the library, Windows, the score on our cameras, which model is official, a real phone, and the accuracy numbers. Now Jarem explains consensus, the algorithms that keep the log identical on every instance."),
)
