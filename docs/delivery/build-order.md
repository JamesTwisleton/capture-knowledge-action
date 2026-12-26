# Build order

What can start, and what it waits for. Each ticket's brief has the detail. Line counts are estimates
without tests.

| PR | What it adds | Waits for | Lines |
|---|---|---|---|
| T26 PR 1 | Ports on this computer only | Built: [PR 45](https://github.com/JamesTwisleton/capture-knowledge-action/pull/45) | 50 |
| T26 PR 2 | Sign-in and roles | PR 41. In review: [PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46) | 450 |
| T08 part 1 | The gates and thresholds | T13. In review: [PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47) | 600 |
| T08 part 2 | An LLM answering yes/no questions | Nothing. In review: [PR 48](https://github.com/JamesTwisleton/capture-knowledge-action/pull/48) | 600 |
| T08 part 3 | Jev answering the same questions | T08 part 2. In review: [PR 51](https://github.com/JamesTwisleton/capture-knowledge-action/pull/51) | see PR |
| T08 evals | Invented meetings with known answers, and the scoring | Nothing. In review: [PR 49](https://github.com/JamesTwisleton/capture-knowledge-action/pull/49) | see PR |
| T08 evals, real questions | The evals ask what the pipeline asks | T08 part 4 and the evals. In review: [PR 54](https://github.com/JamesTwisleton/capture-knowledge-action/pull/54) | see PR |
| **T08 part 4** | Words the questions about tickets, and connects parts 2 and 3 to the gates. **Until it lands, CKA scores nothing** | T08 parts 1 to 3. In review: [PR 53](https://github.com/JamesTwisleton/capture-knowledge-action/pull/53) | see PR |
| T22 | Meeting script and the 40 demo issues | Nothing. In review: [PR 44](https://github.com/JamesTwisleton/capture-knowledge-action/pull/44) | see PR |
| **T30 part 1** | A pipeline ID on every event and stored row ([brief](briefs/T30.md)) | T08 part 1, and its own decisions. In review: [PR 60](https://github.com/JamesTwisleton/capture-knowledge-action/pull/60) | 300 |
| T15 A | Stored proposals, and the API contract | T30 part 1. In review: [PR 62](https://github.com/JamesTwisleton/capture-knowledge-action/pull/62) | 450 |
| T15 B | Accepting and rejecting; the one service that applies an action | T15 A, T13. In review: [PR 66](https://github.com/JamesTwisleton/capture-knowledge-action/pull/66) | 400 |
| T15 C | Activity, notes, status | T15 A. In review: [PR 69](https://github.com/JamesTwisleton/capture-knowledge-action/pull/69) | 400 |
| T15 D | Prompts endpoint | T30's decision on prompts. In review: [PR 63](https://github.com/JamesTwisleton/capture-knowledge-action/pull/63) | 120 |
| T19-1 | Guard, seed and repair the demo issues | T13. Settle T22's issue list before seeding. In review: [PR 50](https://github.com/JamesTwisleton/capture-knowledge-action/pull/50) | 500 |
| T19-2 | Demo database and vault, local wipe, seeded history, endpoint | T19-1, T15 A, T23-3. In review: [PR 81](https://github.com/JamesTwisleton/capture-knowledge-action/pull/81) | 400 |
| T23-1 | The arithmetic: one pipeline's decisions in, suggestions out | Nothing. In review: [PR 58](https://github.com/JamesTwisleton/capture-knowledge-action/pull/58) | 200 |
| T23-2 | Link and dismiss unmatched mentions | T15 B, T13. In review: [PR 67](https://github.com/JamesTwisleton/capture-knowledge-action/pull/67) | 400 |
| T23-3 | Suggestions endpoint, changing a line | T23-1, T23-2, T08 part 1. In review: [PR 70](https://github.com/JamesTwisleton/capture-knowledge-action/pull/70) | 350 |
| T17-1 | Failed state, retry, dismiss (T15 B does the restart recovery) | T15 B, T13. In review: [PR 71](https://github.com/JamesTwisleton/capture-knowledge-action/pull/71) | 500 |
| T17-2 | Failed scoring, switch provider | T17-1, T08 parts 3 and 4. In review: [PR 76](https://github.com/JamesTwisleton/capture-knowledge-action/pull/76) | 400 |
| T16 | Screens, each merging after the endpoint it calls | T15, T23. In review: A [PR 73](https://github.com/JamesTwisleton/capture-knowledge-action/pull/73), B [PR 77](https://github.com/JamesTwisleton/capture-knowledge-action/pull/77), C [PR 78](https://github.com/JamesTwisleton/capture-knowledge-action/pull/78). Part E also gets the Retry and Dismiss buttons for failed actions | see brief |
| T18-1 | MCP endpoint, its key, two tools | PR 41, T26 PR 2: both configure Spring Security. In review: [PR 64](https://github.com/JamesTwisleton/capture-knowledge-action/pull/64) | 300 |
| T18-2 | The published spec, covering every tool | T18-4. In review: [PR 96](https://github.com/JamesTwisleton/capture-knowledge-action/pull/96) | 400 |
| T18-3 | Read tools | T15, T18-1. In review: [PR 79](https://github.com/JamesTwisleton/capture-knowledge-action/pull/79) | 300 |
| T18-4 | Acting tools, assistant test | T17, T23, T18-3. In review: [PR 83](https://github.com/JamesTwisleton/capture-knowledge-action/pull/83) | 350 |
| T20-2 | Google consent in a container | PR 41, T26 PR 1. In review: [PR 59](https://github.com/JamesTwisleton/capture-knowledge-action/pull/59) | 150 |
| T20-3 | `setup.sh`, `start.sh`, acceptance check | T20-2, T13, T18-1, T26 PR 2, and the setting names from T08 parts 2 and 3. In review: [PR 80](https://github.com/JamesTwisleton/capture-knowledge-action/pull/80) | 400 |
| T20-4 | Setup guide | T20-3. In review: [PR 87](https://github.com/JamesTwisleton/capture-knowledge-action/pull/87) | 250 |
| T24 | A second provider per stage | T25-1, T30 part 1. In review: contracts [PR 94](https://github.com/JamesTwisleton/capture-knowledge-action/pull/94), ticket keys [PR 104](https://github.com/JamesTwisleton/capture-knowledge-action/pull/104), local folder [PR 105](https://github.com/JamesTwisleton/capture-knowledge-action/pull/105), Jira [PR 106](https://github.com/JamesTwisleton/capture-knowledge-action/pull/106), Confluence [PR 109](https://github.com/JamesTwisleton/capture-knowledge-action/pull/109) | see brief |
| T25-1 | Providers looked up per event, so they can change | T08, T13, T30 part 1. Comes before T24, so new providers are written once. In review: [PR 74](https://github.com/JamesTwisleton/capture-knowledge-action/pull/74) and [PR 75](https://github.com/JamesTwisleton/capture-knowledge-action/pull/75) | 600 |
| T25-2 | Versioned configuration in the database | T25-1. In review: [PR 82](https://github.com/JamesTwisleton/capture-knowledge-action/pull/82) | 500 |
| T25-3 | Propose, approve, check and switch | T25-2, T26. In review: [PR 90](https://github.com/JamesTwisleton/capture-knowledge-action/pull/90), [PR 107](https://github.com/JamesTwisleton/capture-knowledge-action/pull/107), [PR 108](https://github.com/JamesTwisleton/capture-knowledge-action/pull/108) | 550 |
| T25-4 | Setup and approval page | T25-3, T16, T20. In review: [PR 114](https://github.com/JamesTwisleton/capture-knowledge-action/pull/114) | 600 |
| T25-5 | MCP setup tools | T25-3, T18; T24 for Confluence | 300 |
| T27 PR 1 | Durable queues, not yet used by the pipeline | PR 41. In review: [PR 52](https://github.com/JamesTwisleton/capture-knowledge-action/pull/52) | 250 |
| T27 PR 2 | The pipeline uses them, so events survive a restart | T27 PR 1, T08 part 1. In review: [PR 61](https://github.com/JamesTwisleton/capture-knowledge-action/pull/61) | 30 |
| T27 PR 3 | Scanning, pinned CI actions, steadier downloads | Nothing. In review: [PR 55](https://github.com/JamesTwisleton/capture-knowledge-action/pull/55) | 120 |
| T27 PR 4 | Production images | Nothing; must fit T26 PR 2. In review: [PR 56](https://github.com/JamesTwisleton/capture-knowledge-action/pull/56) | 300 |
| PRD corrections | One PR and one version bump for the decisions the PRD contradicts | [PR 48](https://github.com/JamesTwisleton/capture-knowledge-action/pull/48), which takes v0.9.10. In review: [PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57), v0.9.11 | docs |

**Merging**

One line, from the bottom: 41, 45, 65, 72, 42, 43, 47, 53, 52, 60, 61, 62, 66, 67, 63, 69, 70, 71, 74, 76, 46, 64, 75,
55, 59, 80, 50, 81, 73, 77, 78, 79, 84, 85, 83, 82, 91, 96, 94, 93, 87, 56, 68, 44, 57, 92, 102, 103, 90, 97, 104, 106.

Checked on 26 December: each contains the one before it (43 stands beside 42), and the top merges into `main` without a
conflict. Next come 107, 108, 105, 109, 100, 101 and 114, once each has been joined to the top. The PRs marked
`[Beyond scope]` come last: 89, 86, 88, 99, 95, 98, 110, 113, 111, 112. No ticket depends on them, so any can be closed instead.

- James merges, and nobody else. Before each merge, the coordinating session points that PR at `main` and marks it
  ready. Otherwise GitHub would merge it into the branch below.
- Use "Create a merge commit", never squash or rebase, or the conflicts come back.

**Rules for builders**

- [PR 53](https://github.com/JamesTwisleton/capture-knowledge-action/pull/53) merges into [PR 54](https://github.com/JamesTwisleton/capture-knowledge-action/pull/54) only after James's blind sheet is finished and committed.
- Whichever of [PR 55](https://github.com/JamesTwisleton/capture-knowledge-action/pull/55) and [PR 56](https://github.com/JamesTwisleton/capture-knowledge-action/pull/56) merges second adds the production images to the scan, and gives the
  backend one the cached downloads.
- [PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46) must pin its `setup-node` action once [PR 55](https://github.com/JamesTwisleton/capture-knowledge-action/pull/55) has merged.
- [PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46) (sign-in) merges before [PR 56](https://github.com/JamesTwisleton/capture-knowledge-action/pull/56) (production images). Without it, anyone who can
  open the production address can read meeting titles.
- The `Host` check ([PR 65](https://github.com/JamesTwisleton/capture-knowledge-action/pull/65)), a small T26 PR stacked on [PR 45](https://github.com/JamesTwisleton/capture-knowledge-action/pull/45), merges before T15 B. Without it, a hostile website could
  reach the accept and reject endpoints through DNS rebinding.
- [PR 61](https://github.com/JamesTwisleton/capture-knowledge-action/pull/61) and [PR 62](https://github.com/JamesTwisleton/capture-knowledge-action/pull/62): whichever merges second gives `TriageRecorder`'s listener a permanent name, or the code
  won't compile. Both come after [PR 60](https://github.com/JamesTwisleton/capture-knowledge-action/pull/60).
- The pipeline PRs merge in one line: 47, 53, 52, 60, [PR 61](https://github.com/JamesTwisleton/capture-knowledge-action/pull/61), 62, then 66. Migrations V5 to V8 follow it. [PR 60](https://github.com/JamesTwisleton/capture-knowledge-action/pull/60) refuses an event with no pipeline ID, so
  with 61 first, meetings waiting during the upgrade would be set aside as failed.
- PRs [45](https://github.com/JamesTwisleton/capture-knowledge-action/pull/45), [65](https://github.com/JamesTwisleton/capture-knowledge-action/pull/65) and [72](https://github.com/JamesTwisleton/capture-knowledge-action/pull/72) (T26) merge straight after [PR 41](https://github.com/JamesTwisleton/capture-knowledge-action/pull/41), so that CKA is
  never run without them.
- T25-1 waits for T15 A and T27 PR 2, because all three change how the pipeline is wired.
- T17-1 and T23-2 edit the same files. Run them one after the other.
- Put each operation in a service class, not the controller: MCP and the setup page call the same methods.
- Once T26 PR 2 merges, every new endpoint must be listed with its role in the same PR, or it is
  refused.
- A migration takes the next free number when it merges. PRs 47 and 52 both
  add a V5: PR 47 merges first, and PR 52 renames its
  file to V6. T30 part 1 takes V7 and merges after both.
- `.env.example`, `application.yaml` and `api/AGENTS.md` are shared. Expect small conflicts.
- Nobody creates an issue in `cka-demo` before it is seeded. Its numbers can only be used once.
