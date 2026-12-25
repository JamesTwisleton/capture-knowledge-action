# Each commit is checked once

**Beyond scope:** no ticket asks for this. Close it unmerged, and CI goes back to running twice for each push.

On 24 December GitHub had 55 runs waiting. Almost half were for commits already replaced, and every push to a PR was
checked twice: once for the push and once for the PR.

| | Before | Now |
| --- | --- | --- |
| A push to a PR | Two CI runs | One |
| A second push while the first is running | Both finish | The first is cancelled |
| A push to `main` | One run | The same, and never cancelled |
| A push to a branch without a PR | One run | None. Open a draft PR to get one |

`Java formatting (Spotless)`, the check `main` requires, keeps its name and still reports on every PR.

## Still weak

- **A new PR's first run downloads Maven's packages again.** GitHub lets a PR read only its own saved packages, its base
  branch's and `main`'s. The runs for a push were what saved them for a base branch. Once this is on `main`, its own run
  saves them for everybody.
- **A PR that conflicts with its base gets no run at all.** GitHub checks the two merged together. The missing check is
  the sign.
- **That a run on `main` is never cancelled is read from the settings, and not tried**, because nothing is pushed there.
