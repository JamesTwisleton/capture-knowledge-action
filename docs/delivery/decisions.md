# Decisions waiting for James

Open, as of 23 December 2026:

- **[T30](briefs/T30.md), several pipelines:** whether two routes may read one folder, and what happens to a
  removed route's history. Both affect only the later part.
- **[PR 43](https://github.com/JamesTwisleton/capture-knowledge-action/pull/43), GitHub comments:** whether the full path to the note may appear on a ticket, and whether
  "captured on" is acceptable as the date.
- **[PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46), sign-in:** Microsoft accounts are refused, because Microsoft does not say whether an
  address is verified. Is that acceptable?
- **[PR 50](https://github.com/JamesTwisleton/capture-knowledge-action/pull/50), demo reset:** an added check that the repository is named `cka-demo` or starts with
  `cka-demo-`.

Every other answer is recorded in its [brief](briefs/).

Decided by James on 23 December 2026:

- **Comments ([PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47)):** at most 10 automatic comments per meeting; the rest go to triage.
- **Closing ([PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47)):** considered from 50%, and a person always approves.
- **What is judged ([PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47)):** the transcript only, not the summary.
- **What is sent ([PR 53](https://github.com/JamesTwisleton/capture-knowledge-action/pull/53)):** open tickets only, each with its title and the first 300 characters
  of its description.
- **Summary prompts ([T30](briefs/T30.md)):** shared by every route.
- **The blind check ([PR 49](https://github.com/JamesTwisleton/capture-knowledge-action/pull/49)):** 150 passages. Everything is relabelled if weighted agreement is
  below 90%, the proposed default, which James has not objected to.

Two chosen against the recommendation: several pipelines in one installation ([T25](briefs/T25.md)),
and a switch for automatic closing, off by default ([T16](briefs/T16.md)).

Expected later:

- Whether access is per pipeline, before a second team's meetings go in ([T26](briefs/T26.md)).
