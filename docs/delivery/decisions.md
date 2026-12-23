# Decisions waiting for James

Open, as of 22 December 2026:

- **[T30](briefs/T30.md), several pipelines:** three questions. The one about prompts holds up T15; the other two affect only the later part.
- **[PR 47](https://github.com/JamesTwisleton/capture-knowledge-action/pull/47), T08's gates:** a cap on
  automatic comments, when to suggest a close, and whether to read the summary as well.
- **[PR 53](https://github.com/JamesTwisleton/capture-knowledge-action/pull/53), T08's questions:** whether closed tickets are scored (open only
  recommended, because sending every ticket would eventually pass Jev's request limit), and whether
  the first 300 characters of a ticket's description are sent with its title.
- **[PR 43](https://github.com/JamesTwisleton/capture-knowledge-action/pull/43), GitHub comments:** whether the full path to the note may appear on a ticket, and whether
  "captured on" is acceptable as the date.
- **[PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46), sign-in:** Microsoft accounts are refused, because Microsoft does not say whether an
  address is verified. Is that acceptable?
- **[PR 50](https://github.com/JamesTwisleton/capture-knowledge-action/pull/50), demo reset:** an added check that the repository is named `cka-demo` or starts with
  `cka-demo-`.

Every other answer is recorded in its [brief](briefs/).

Decided on 23 December 2026: the blind check uses 150 passages. Everything is relabelled if weighted
agreement is below 90%, the proposed default, which James has not objected to.

Two chosen against the recommendation: several pipelines in one installation ([T25](briefs/T25.md)),
and a switch for automatic closing, off by default ([T16](briefs/T16.md)).

Expected later:

- Whether access is per pipeline, before a second team's meetings go in ([T26](briefs/T26.md)).
