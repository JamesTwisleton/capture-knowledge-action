# Build order

What can start, and what it waits for. Each ticket's brief has the detail. Line counts are estimates
without tests.

| PR | What it adds | Waits for | Lines |
|---|---|---|---|
| T26 PR 1 | Ports on this computer only | Built: [PR 45](https://github.com/JamesTwisleton/capture-knowledge-action/pull/45) | 50 |
| T26 PR 2 | Sign-in and roles | PR 41. In review: [PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46) | 450 |
| T08 part 1 | The gates and thresholds | T13. In review: [PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47) | 600 |
| T08 part 2 | The LLM and Jev answering questions | T08 part 1. In review: [PR 48](https://github.com/JamesTwisleton/capture-knowledge-action/pull/48) | 600 |
| T08 part 4 | The questions, joined to the gates | T08 parts 1 and 2, and Jev ([PR 51](https://github.com/JamesTwisleton/capture-knowledge-action/pull/51)). In review | 250 |
| **T30 part 1** | A pipeline ID on every event and stored row ([brief](briefs/T30.md)) | T08 part 1, and its own decisions | 300 |
| T15 A | Stored proposals, and the API contract | T30 part 1 | 450 |
| T15 B | Accepting and rejecting; the one service that applies an action | T15 A, T13 | 400 |
| T15 C | Activity, notes, status | T15 A | 400 |
| T15 D | Prompts endpoint | T30's decision on prompts | 120 |
| T19-1 | Guard, seed and repair the demo issues | T13. Being built | 500 |
| T19-2 | Demo database and vault, local wipe, seeded history, endpoint | T19-1, T15 A, T23-3 | 400 |
| T23-1 | The arithmetic: one pipeline's decisions in, suggestions out | Nothing | 200 |
| T23-2 | Link and dismiss unmatched mentions | T15 B, T13 | 400 |
| T23-3 | Suggestions endpoint, changing a line | T23-1, T23-2, T08 part 1 | 350 |
| T17-1 | Failed state, retry, dismiss, restart recovery | T15 B, T13 | 500 |
| T17-2 | Failed scoring, switch provider | T17-1, T08 part 2 | 400 |
| T16 | Screens, each merging after the endpoint it calls | T15, T23 | see brief |
| T18-1 | MCP endpoint, its key, two tools | PR 41, T26 PR 2: both configure Spring Security | 300 |
| T18-2 | The published spec | T08, T13, T15 | 400 |
| T18-3 | Read tools | T15, T18-1 | 300 |
| T18-4 | Acting tools, assistant test | T17, T23, T18-3 | 350 |
| T20-2 | Google consent in a container | PR 41, T26 PR 1 | 150 |
| T20-3 | `setup.sh`, `start.sh`, acceptance check | T20-2, T13, T08 part 2's setting names | 400 |
| T20-4 | Setup guide | T20-3 | 250 |
| T24 | A second provider per stage | T30 part 1; T25-1 first or alongside | see brief |
| T25-1 | Providers looked up per event, so they can change | T08, T13, T30 part 1. Comes before T24, so new providers are written once | 600 |
| T25-2 | Versioned configuration in the database | T25-1 | 500 |
| T25-3 | Propose, approve, check and switch | T25-2, T26 | 550 |
| T25-4 | Setup and approval page | T25-3, T16, T20 | 600 |
| T25-5 | MCP setup tools | T25-3, T18; T24 for Confluence | 300 |
| T27 PR 1 | Events survive a restart | PR 41. Being built | see brief |
| PRD corrections | One PR and one version bump for the decisions the PRD contradicts | Nothing | docs |

**Rules for builders**

- T17-1 and T23-2 edit the same files. Run them one after the other.
- Put each operation in a service class, not the controller: MCP and the setup page call the same methods.
- A migration takes the next free number when it merges. T08 has V5.
- `.env.example`, `application.yaml` and `api/AGENTS.md` are shared. Expect small conflicts.
- Nobody creates an issue in `cka-demo` before it is seeded. Its numbers can only be used once.
