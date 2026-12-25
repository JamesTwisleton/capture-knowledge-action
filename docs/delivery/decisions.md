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

New on 23 December 2026. None of these holds up a builder yet:

- **Automatic closing ([PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57)):** with the switch on, nobody approves a close, so should it need more
  than 50%? *Suggested: the same line as automatic comments, 90% to start.*
- **One line or two ([PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57)):** if the 50% floor rises, does the line for closing rise with it?
  *Suggested: yes, one line.*
- **Comments held back by the limit of 10 ([PR 58](https://github.com/JamesTwisleton/capture-knowledge-action/pull/58)):** do people's decisions on them count towards
  suggestions? *Suggested: no, as built.*
- **Evidence for a suggestion ([PR 58](https://github.com/JamesTwisleton/capture-knowledge-action/pull/58)):** are ten decisions next to the new line enough? Because CKA looks
  again after every decision, the 36 protects less than the T23 brief says. *Suggested: keep ten while a
  person approves every move.*
- **The minimum of 36 ([PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57)):** does it apply to suggesting another provider too? *Suggested: yes.*
- **GitHub settings ([PR 55](https://github.com/JamesTwisleton/capture-knowledge-action/pull/55)):** Dependabot alerts, required scan jobs and pinned actions. *Suggested: all
  three, once PR 55 is on `main`.*
- The smaller points are listed in [PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57) and [PR 58](https://github.com/JamesTwisleton/capture-knowledge-action/pull/58).

New on 24 December 2026. Each is built the cautious way for now, so none holds up a builder.

Roles ([PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46)):

- Only an administrator may dismiss anything, link a mention to a ticket, or see the list of open tickets. Should an
  approver? *Suggested: yes. It is the same kind of judgement as accept and reject.*
- Only an administrator may send a meeting to the other decision provider, or read the prompts, thresholds,
  suggestions and migration history. *Suggested: keep. They are settings.*
- Every viewer sees the status page, with the vault's folder, the Drive folder, the repository and the broker's address. *Suggested:
  keep. The page is the first one everybody opens.*
- Decisions now carry an email address, which every viewer can see. *Suggested: keep.*

Unmatched mentions ([PR 67](https://github.com/JamesTwisleton/capture-knowledge-action/pull/67)):

- Linking is refused when this meeting's comment on that ticket is waiting, failed, was rejected or was dismissed.
  Should it post instead? *Suggested: keep refusing. The person can act on one that is waiting or failed. One that was
  rejected or dismissed stays so: comment on GitHub yourself.*
- A closed ticket can't be linked. Should linking be allowed without a comment? *Suggested: not in the first version.*
- A link or dismissal can't be undone. *Suggested: acceptable for the first version.*
- If a meeting is done again, passages someone dismissed come back. *Suggested: acceptable for now.*

Changing thresholds ([PR 70](https://github.com/JamesTwisleton/capture-knowledge-action/pull/70)):

- The line for closing can't be moved, because a person approves every close. *Suggested: right until automatic
  closing exists.* This goes with the closing questions above.
- If someone rejects a proposal between a suggestion being shown and applied, the line still moves, recorded as not
  suggested. *Suggested: keep. A person chose the value.*
- A line can go anywhere that keeps the two apart, even a floor of 0. *Suggested: set a lowest floor, because 0
  would list every passage scored.*
- One linked mention stops CKA suggesting a higher floor. *Suggested: keep, until there are real decisions.*
- A higher floor also hides spoken requests to close a ticket; the warning says so. *Suggested: enough.*
- Should a page let an administrator set both lines by hand? Triage only offers what CKA suggests, so nobody can move a
  line back there ([T16 part E2](walkthroughs/T16-E2.md)). *Suggested: yes, as its own small ticket.*

Retrying failures ([PR 71](https://github.com/JamesTwisleton/capture-knowledge-action/pull/71)):

- A retry never closes a ticket that was ever reopened, even long ago; a person closes it on GitHub instead.
  *Suggested: keep. The looser rule let a retry close a reopened ticket in two reviews.*

Unlike those above, the next two are not built the cautious way yet.

Staying signed in ([PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46), [PR 73](https://github.com/JamesTwisleton/capture-knowledge-action/pull/73)):

- A page checks for updates every 3 seconds while it is showing, and that counts as activity. So nobody who leaves one
  showing is ever signed out for being idle. *Suggested: end every session after 12 hours, whatever happens in it.*

What an assistant reads ([PR 79](https://github.com/JamesTwisleton/capture-knowledge-action/pull/79)):

- An assistant with the key can read whole transcripts, which go to the company that runs the assistant. Each read is now
  recorded, and one that cannot be is refused ([brief](walkthroughs/T18-read-record.md)). *Suggested: right.*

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
