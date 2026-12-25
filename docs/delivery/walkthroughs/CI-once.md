# Each push to a PR is checked once

**Beyond scope:** no ticket asks for this. Close it unmerged, and CI goes back to running twice for each push.

On 24 December GitHub had 55 runs waiting. Almost half were for commits already replaced, and every push to a PR was
checked twice: once for the push and once for the PR.

| | Before | Now |
| --- | --- | --- |
| A push to a PR | Two CI runs | One |
| A second push while the first is running | Both finish | The first is cancelled |
| A push to `main` | One run | The same, and never cancelled |
| A push to a branch without a PR | One run | None. Open a draft PR to get one |

A branch gets this once it has merged this commit. `Java formatting (Spotless)`, the check `main` requires, keeps its name and still reports on every PR.

Maven's files are now downloaded once per PR and shared, not once in each job. On 25 December eighteen new PRs at once
made Maven Central refuse our downloads, and three PRs went red with nothing wrong in them. The formatting job downloads first,
the other CI jobs wait for it (they still run if the formatting is wrong), and a refused download is retried for 10 minutes instead of 4.5.
Tests are never retried.

## Still weak

- **A new PR downloads Maven's and npm's packages again until one of its runs finishes.** GitHub lets a PR read only its own saved packages, its base
  branch's and `main`'s. The runs for a push were what saved them for a base branch. Once this is on `main`, its own run
  saves them for every PR that asks for the same packages.
- **A PR that conflicts with its base gets no run at all.** GitHub checks the two merged together. The required
  check is then missing. Fix the conflict and push. If it cleared without a push, close the PR and open it again.
