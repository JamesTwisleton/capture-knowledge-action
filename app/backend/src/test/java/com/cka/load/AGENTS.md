# `com.cka.load`: how much CKA can take

`LoadTest` runs the whole of CKA with a real broker, database and vault. Claude, Jev and GitHub are stand-ins, so it
costs nothing. What it measured is in [`docs/load-test.md`](../../../../../../../../docs/load-test.md).

- **The short version runs with the other tests. The full one is `CKA_LOAD=full`.** The workflow `load-test.yml` runs
  that on a machine that does nothing else, for a PR that changes this folder.
- **It asserts what comes out, never how fast.** A time that fails a build fails it by chance on a shared machine.
- **`StandInJev` refuses what Jev refuses: too many tokens.** That is how the test found that a large repository stopped
  every meeting. The stand-ins for Claude and GitHub have no limits, so theirs are not tested.
