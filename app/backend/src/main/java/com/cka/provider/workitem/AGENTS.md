# `com.cka.provider.workitem` — work item providers and mappers

`WorkItemProvider` queries the candidate pool and comments on or closes items; `WorkItemMapper`
converts the provider's native items to and from the core `WorkItem`.

| Class | Does |
|---|---|
| `GitHubWorkItemProvider` | Every call to GitHub: list, comment, close, health |
| `GitHubIssueMapper`, `GitHubIssue` | GitHub's JSON to and from `WorkItem` |
| `GitHubException` | Any failure, with GitHub's status, or `null` if there was no answer |
| `AutomaticComment` | What a comment says, and the hidden marker naming its chain |

`CKA_PROVIDER_WORKITEM=github` selects it. The pipeline does not call it yet: T08 starts
`ActionStage`.

- **Every work item provider ships a mapper** (PRD 7.9, a named extension point). Native types
  stay inside the provider; only `WorkItem` crosses into the core.
- **Map both type fields.** The generic `WorkItemType` for the core to reason about, and the
  tracker's own label in `providerTypeName`. When nothing fits, `OTHER` plus the label — never a
  false equivalence like "milestone is an epic".
- **Nesting is by `parentId`.** Set it from the tracker's own hierarchy (GitHub sub-issues, Jira
  epic links).
- **One method per operation** (PRD 10), so a team can override how comments are posted without
  replacing the provider. A new operation is a new method, alongside the `ActionType` it performs.
- **Failures surface as `ActionFailed`, not as swallowed exceptions** — T17 builds retry,
  switch-provider and dismiss on top of that.
- **One comment per chain and issue.** `comment` skips an issue that already has a comment ending
  in the same marker. So a meeting that mentions an issue in three passages gets one comment, and
  whoever calls it chooses which excerpt. Text with no marker is always posted.
- **Other people's words go inside code.** Meeting names and excerpts can hold `@mentions`, links
  and `-->`. `AutomaticComment` shows them as code and replaces backticks, the only way out of it.
  Build a comment there, not by hand.

## Gotchas

- **RestClient does not treat a 3xx as a failure.** A renamed repository answers 301, so without
  the status handler here a comment would be lost and look posted. Redirects are not followed.
- **Follow GitHub's `Link` header; never count pages.** Its next link carries a cursor.
- **The JDK's HTTP client quotes a malformed header value in its exception**, token included, which
  is why the constructor checks the token's characters first.
- **Do not wait for `comment` on the common pool.** The JDK's client finishes requests there, so
  callers blocked on the lock can starve the one holding it. Broker threads are fine.
