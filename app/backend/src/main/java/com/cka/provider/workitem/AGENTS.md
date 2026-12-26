# `com.cka.provider.workitem` — work item providers and mappers

`WorkItemProvider` queries the candidate pool and comments on or closes items; `WorkItemMapper`
converts the provider's native items to and from the core `WorkItem`.

| Class | Does |
|---|---|
| `GitHubWorkItemProvider` | Every call to GitHub: list, comment, close, health |
| `GitHubIssueMapper`, `GitHubIssue` | GitHub's JSON to and from `WorkItem` |
| `JiraWorkItemProvider` | The same for one Jira Cloud project (T24) |
| `JiraIssueMapper`, `JiraIssue` | Jira's JSON to and from `WorkItem`, and which statuses count as closed |
| `JiraComment` | Writes a comment as a Jira document, with the meeting in a comment property |
| `TrackerHttp` | What both do over HTTP: refuse any answer but a success, keep secrets out of errors, report health |
| `TrackerException` | Any failure, with the tracker's status, or `null` if there was no answer |
| `MeetingComment` | The facts a comment states, with no formatting, for any tracker |
| `CommentPolicy` | Builds one, and is the only place that decides whether it holds the excerpt |
| `GitHubComment` | Writes one as Markdown, ending in the hidden marker |

`CKA_PROVIDER_WORKITEM=github` or `jira` selects one. `ActionStage` (T08) and `TriageService` (T15)
call this package.

- **Every work item provider passes `WorkItemContract`** (T24), in this package's tests. A rule below that
  holds for any tracker is tested there.
- **Every work item provider ships a mapper** (PRD 7.9, a named extension point). Native types
  stay inside the provider; only `WorkItem` crosses into the core.
- **Map both type fields.** The generic `WorkItemType` for the core to reason about, and the
  tracker's own label in `providerTypeName`. When nothing fits, `OTHER` plus the label — never a
  false equivalence like "milestone is an epic".
- **Return closed items too, marked `closed`.** They are never scored or commented on, but the decision
  provider has to know they exist. `comment` checks again and fails, because a ticket can be closed
  while the meeting is judged.
- **Nesting is by `parentId`.** Set it from the tracker's own hierarchy (GitHub sub-issues, Jira
  epic links).
- **One method per operation** (PRD 10), so a team can override how comments are posted without
  replacing the provider. A new operation is a new method, alongside the `ActionType` it performs.
- **Failures are thrown, never swallowed**, and end with `MAY_BE_DONE` if the change may still have been made. A
  person then retries or dismisses the action (T17), so both operations must be safe to repeat.
- **One comment per meeting and issue, and every provider keeps that promise.** `comment` does
  nothing if the issue already has one about the meeting. The meeting is matched, not the chain:
  a retry or a recapture starts a new chain. So a meeting that mentions an issue in three passages
  gets one comment, and the caller chooses which excerpt.
- **The source ID identifies the meeting**, as it does in capture. The marker holds its hash, and the
  chain ID beside it is for finding what CKA wrote, never for matching. A comment from before T24 has the
  title's hash instead, which is still recognised, so no ticket gets a second one after an upgrade.
- **`close` leaves a closed item alone and says so**, so that the audit chain does not credit CKA with it. On
  a retry it also refuses a reopened one: the first try may have closed it, and somebody disagreed. That rule
  compares no times, because this computer's clock and GitHub's can be minutes apart.
- **Other people's words go inside code.** Meeting names and excerpts can hold `@mentions`, links
  and `-->`. `GitHubComment` shows them as code and replaces backticks, the only way out of it.
- **`createIssue`, `updateIssue` and `deleteComment` are for [`com.cka.demo`](../../demo/AGENTS.md) only**,
  which checks the repository first. The pipeline uses `WorkItemProvider`, which has none of them.
- **Take a `MeetingComment` from `CommentPolicy`, not from its builder**, or the excerpt setting is
  bypassed.

## Jira

Written from Atlassian's published description and never run against a real Jira. `JiraLiveTest` is how to.

- **Jira has no close.** `close` takes whichever move leads to `JIRA_CLOSE_STATUS`, and asks for the moves each time
  because they depend on where the ticket is. If there is none, or it needs a field, it fails and says so.
- **Listed comments come without their properties**, so they are asked for again by id, through `/comment/list`.
  Jira's description offers properties nowhere else in bulk.
- **Jira follows a ticket that was moved to another project.** Compare the key in its answer.
- **A comment made through this API is shown to a service project's customers**, and Atlassian's
  description of version 3 gives no way to stop that. So `comment` refuses there.
- **A caller Jira does not know may be anonymous, and find nothing.** An empty list is checked against the project.
- **Never put anything but the project's key into JQL.** It is a query language.

## Gotchas

- **RestClient does not treat a 3xx as a failure.** A renamed repository answers 301, so without
  the status handler here a comment would be lost and look posted. Redirects are not followed.
- **Follow GitHub's `Link` header; never count pages.** Its next link carries a cursor.
- **The JDK's HTTP client quotes a malformed header value in its exception**, token included, which
  is why the constructor checks the token's characters first.
- **Do not wait for `comment` on the common pool.** The JDK's client finishes requests there, so
  callers blocked on the lock can starve the one holding it. Broker threads are fine.
