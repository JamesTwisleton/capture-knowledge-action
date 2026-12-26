# `com.cka.provider.workitem` — work item provider tests

Tests for [`main/.../provider/workitem`](../../../../../../main/java/com/cka/provider/workitem/AGENTS.md).

`WorkItemMapperTest` states the mapping contract from PRD 7.9 as executable assertions: the
tracker's own type label survives alongside the generic type, a type with no good generic match
becomes `OTHER` rather than a convenient near-equivalent, children keep their parent, and a round
trip back to the tracker's shape changes nothing. It runs against `TicketMapper`, the stand-in in
[`com.cka.testsupport`](../../../testsupport/AGENTS.md), because T05 ships no real provider.

| Class | Covers |
|---|---|
| `WorkItemContract` | what the pipeline relies on from any tracker (T24). A new provider's test extends it |
| `GitHubWorkItemProviderTest` | that contract, and what only GitHub does, over real HTTP against `FakeGitHub` |
| `GitHubIssueMapperTest` | the same contract, kept by the GitHub mapper |
| `GitHubCommentTest` | what a comment says, whose meeting it is about, and that hostile text stays inside code |
| `WorkItemWiringTest` | GitHub's address and the excerpt setting in the real `application.yaml`, and two GitHubs at once |
| `AcceptOnGitHubTest` | the whole application: an accepted proposal or a linked mention reaches `FakeGitHub` once, and a stop is recovered at startup |
| `JiraWorkItemProviderTest` | the same contract, and what only Jira does, against `FakeJira` |
| `JiraLiveTest` | a real Jira; skipped unless its variables are set, and not yet run by anybody |
| `GitHubLiveTest` | a real repository; skipped unless its variables are set. Never `cka-demo`, whose numbers are reserved |

- **A new mapper gets its own test.** Treat `WorkItemMapperTest` as the worked example to follow,
  not as coverage that already includes your mapper — it tests the stand-in only.
- **`FakeGitHub` is a server, not a mock**, because paging, statuses and headers are what is under
  test. It serves two items a page, whatever it is asked for, and remembers what is closed. The
  stand-in for another tracker must do the same, or the contract's paging and closing tests prove nothing.
- **Don't mock a mapper.** Stubbing `toWorkItem` to return a `WorkItem` asserts nothing, since the
  mapping is what is under test.
