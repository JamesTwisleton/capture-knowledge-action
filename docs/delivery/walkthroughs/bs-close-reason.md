# Beyond scope: a closed ticket can say why

## The brief

**If you close this unmerged,** a ticket CKA closes goes on showing only that it was closed. Why, and that a person
approved it, stays in CKA, where most people never look. No ticket depends on this.

**Purpose.** With this, the ticket can say so itself. **It is off unless you turn it on.**

```
A person approved closing this item in CKA.

Somebody asked for it in `Sprint Refinement`, captured on 22 December 2026 (UTC). CKA's score for that was 93.5%.
```

**What changes when it merges.** Nothing on any ticket, until `app/.env` has the first of these. Both are off by
default. At the first start CKA records a new version of its settings, because there are two more of them.

| Setting | Adds |
|---|---|
| `CKA_COMMENT_ON_CLOSE=true` | The comment above |
| `CKA_COMMENT_INCLUDE_APPROVER=true` | Needs the first. "Approved by", with the name CKA has. With company sign-in that is an **email address**, which a public repository shows to everybody |

What was said in the meeting appears only if `CKA_COMMENT_INCLUDE_EXCERPT` is on, as for any other comment.

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| The comment fails, and CKA closes the ticket again or reopens it | Closing comes first and is a separate request. A retry finds the ticket closed and leaves it alone |
| A retry posts it twice | CKA looks for its own hidden marker before it posts |
| CKA stops between closing and commenting | The action shows as failed after a restart. A person presses Try again, and the comment is posted |
| Somebody else had closed the ticket already | CKA posts nothing, unless its own close may have arrived. The comment says that a person approved, never "CKA closed this" |
| Somebody reopens the ticket before the retry, and it is still open | CKA does nothing to it, and says why |
| The approver does not know that their address will be published | **Nothing yet.** The button says "Accept: close" and no more. Tell your team before you turn the second setting on |
| One meeting, captured twice, asks for the same close twice | Each approval may leave its own comment, if both are accepted at the same moment, or one of them was not confirmed |
| Somebody reopens the ticket, and later closes it for their own reason, before the retry | The comment is still posted. Its words stay true, but it was not CKA that closed it that time |

**One thing that may look odd.** If only the comment fails, the action is listed as failed although the ticket is closed. The
message says so: "Ticket 142 is closed. The comment saying why was not confirmed". That is what lets Try again finish it.
If you dismiss it instead, the ticket stays closed without a reason, and the page then says only "Failed, then dismissed".
The audit trail keeps the rest.

**What the reviewers found.** Three fresh reviews, all findings fixed or listed above. The worst: a failed database read
after closing could report a close that worked as a failure, even with this turned off; a retry could explain a close
that somebody else had made; and the audit trail could credit CKA with that close.

**Which test proves it**

| Claim | Test |
|---|---|
| Off by default; names nobody and quotes nothing unless asked | `WorkItemWiringTest.aCloseIsExplainedOnlyWhenTurnedOn` |
| Closed once and explained once, though every answer from GitHub was lost | `AcceptOnGitHubTest.aCloseSaysWhyOnce` |
| A stop halfway loses nothing | `TriageServiceTest.aStopBeforeTheExplanation` |
| Somebody else's close is not explained | `TriageServiceTest.aRetryDoesNotClaimSomebodyElsesClose` |

**For you to decide**

1. *Should the Accept button warn that the approver's address will be published?* Suggested: yes, in a later change, before
   anybody turns the second setting on.
2. *Turn the first setting on for the demo?* Suggested: yes. It shows what CKA is for, and quotes nothing that was said.

**Not proven.** It has run against a stand-in for GitHub, never the real one.

**Say it in your own words to merge:** why is the comment not posted before the ticket is closed?

## Reading order

1. `CommentPolicy.closeReason`: what may be said.
2. `TriageService.close`: the order, and what a retry does.
3. `GitHubWorkItemProvider.sayWhyClosed` and `GitHubComment`: the look before posting, and the marker.
4. `TriageServiceTest`, from `aCloseIsExplained`.

## For the next tracker

`WorkItemProvider` has a new method, `sayWhyClosed`. A second tracker, such as Jira, has to implement it and keep the
same promise: one comment for each approved close, however often it is asked.
