# `com.cka.load`: how much CKA can take

`LoadTest` runs the whole of CKA with a real broker, database and vault. Claude, Jev and GitHub are stand-ins, so it
costs nothing. What it measured is in [`docs/load-test.md`](../../../../../../../../docs/load-test.md).

- **The short version runs with the other tests. The full one is `CKA_LOAD=full`**, by hand, on a quiet machine.
- **It asserts what comes out, never how fast.** A time that fails a build fails it by chance on a shared machine.
- **The stand-ins refuse what the real services refuse.** `StandInJev` has Jev's token limits, and that is how the
  test found that a large repository stopped every meeting. A stand-in that takes anything proves little.
