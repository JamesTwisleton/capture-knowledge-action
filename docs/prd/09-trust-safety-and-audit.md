[← Back to the CKA PRD](../../README.md) · Previous: [8. Architecture](08-architecture.md)

## 9. Trust, safety and audit

### 9.1 The gate model

```mermaid
---
title: The gate model, from transcript segment to action
---
%%{init: {"theme":"base","themeVariables":{"background":"#000000","fontSize":"20px","primaryColor":"#000000","primaryTextColor":"#ffffff","primaryBorderColor":"#ffffff","secondaryColor":"#000000","secondaryTextColor":"#ffffff","secondaryBorderColor":"#ffffff","tertiaryColor":"#000000","tertiaryTextColor":"#ffffff","tertiaryBorderColor":"#ffffff","lineColor":"#6e6e6e","textColor":"#ffffff","mainBkg":"#000000","nodeBorder":"#ffffff","nodeTextColor":"#ffffff","clusterBkg":"#000000","clusterBorder":"#ffffff","titleColor":"#6e6e6e","edgeLabelBackground":"#000000"},"flowchart":{"nodeSpacing":80,"rankSpacing":100,"padding":24,"curve":"linear"},"themeCSS":"svg{background:#000000 !important;}"}}%%
flowchart TB
  T["TRANSCRIPT<br/>passage by passage,<br/>never the summary"] ==> G1{"CHECK 1 · MENTION<br/>confidence for each open item,<br/>and for an item not listed"}
  G1 ==>|"not listed,<br/>at or above the floor"| X1["UNMATCHED MENTION<br/>recorded and surfaced;<br/>nothing proposed, but a human<br/>can link it or dismiss it"]
  G1 ==>|"below the floor"| X0["IGNORED<br/>counted in the audit trail"]
  G1 ==>|"between floor<br/>and threshold"| PC["TRIAGE INBOX<br/>proposed comment,<br/>a human confirms"]
  G1 ==>|"at or above<br/>the threshold"| LIM{"WITHIN THE LIMIT OF<br/>AUTOMATIC COMMENTS<br/>for this meeting?"}
  LIM ==>|"no"| PC
  LIM ==>|"yes"| C1["COMMENT ON THE WORK ITEM<br/>low risk, no trigger phrase needed"]
  G1 ==>|"any open item<br/>at 50% or above"| G2{"CHECK 2 · INTENT<br/>trigger phrase present, with<br/>an explicit item ID?"}
  G2 ==>|"no"| X2["NO FURTHER ACTION"]
  G2 ==>|"yes"| G3{"CHECK 3 · DECISION<br/>confidence at or above<br/>the per-action threshold?"}
  G3 ==>|"no"| INBOX["TRIAGE INBOX<br/>a human accepts or rejects,<br/>and that is the final approval"]
  G3 ==>|"yes"| G4{"CHECK 4 · TRUST<br/>is automatic approval<br/>switched on for this type?<br/>off by default"}
  G4 ==>|"no"| INBOX
  G4 ==>|"yes"| ACT["APPLY THE ACTION"]
  C1 -.-> AUD[("AUDIT SERVICE")]
  X1 -.-> AUD
  X0 -.-> AUD
  PC -.-> AUD
  INBOX -.-> AUD
  ACT -.-> AUD
  classDef default fill:#000000,stroke:#ffffff,stroke-width:2px,color:#ffffff
  linkStyle default stroke:#6e6e6e,stroke-width:3px
```

Two generic terms are used throughout. An **action check** is a single check in this chain — mention, intent, decision, trust. An **action threshold** is the value a confidence score is compared against at an action check. The four checks:

- **Check 1 — mention.** The decision provider's confidence that a candidate work item was mentioned, compared against two lines: the **mention threshold** (default 90%) and the **mention floor** (default 50%). Each open item is judged on its own, one yes/no question per passage of the transcript, and an item's score is its highest. The summary is not judged. Four outcomes:
  - *At or above the threshold,* CKA comments on the item automatically — a comment changes nothing, so no trigger phrase and no approval are required. At most 10 per meeting are posted this way (configurable), highest confidence first.
  - *Between the floor and the threshold, or past that limit,* the comment is **proposed in the Triage Inbox** for a human to confirm.
  - *Below the floor,* the item is ignored. One question per item gives every item a score, so without a floor the Inbox would list them all. The audit trail records how many were ignored and the highest score among them.
  - *A reference to an item that is not listed,* at or above the floor, is recorded as an **unmatched mention**.
- **Check 2 — intent.** The team trigger phrase is present and names the item by its ID in the same sentence. It is made for any open item scoring at or above the floor (50% by default), whether or not a comment was posted automatically. Only segments passing this check are ever considered for mutating actions. If CKA is less than 50% sure that a change was asked for, nothing is proposed and only the audit trail records it.
- **Check 3 — decision.** The decision provider's confidence that the requested action is what was asked is at or above the per-action-type threshold.
- **Check 4 — trust.** Automatic approval is switched on for the action type; otherwise the proposal goes to the Triage Inbox. The switch is off by default. *It is not in the MVP, where every state change waits for a person. Whether an item mentioned at only 50% may be closed automatically once the switch exists is [not decided](16-17-open-questions-and-next-steps.md#16-open-questions).*

**What the Triage Inbox holds.** Two different kinds of proposal, which look similar and mean very different things. A **proposed comment** is usually a low-confidence mention: CKA thinks an item may have been discussed but is not sure enough to say so on the item itself. It can also be a confident one held back by the limit on automatic comments. Accepting it posts a comment; rejecting it posts nothing. A **proposed action** is a mutating change — close, transition, assign — and always carries more weight. Both are shown with their confidence, the excerpt they came from, and the provider and model that produced them, so the two are distinguishable at a glance. **Accept all covers comments only**; each proposed action is decided one at a time.

**Unmatched mentions.** Check 1 classifies against the pool of *real* candidate work items, so a reference that corresponds to nothing in the pool cannot produce an action. Rather than disappearing, it is recorded as an **unmatched mention**: written to the action decision chain and shown in the front end as its own state, not as a triage proposal — there is nothing for a human to accept, because CKA found no item to attach the acceptance to. This is deliberately distinct from both a low-confidence mention, which *does* have a candidate and therefore can be proposed, and a rejected proposal, which was a real — if wrong — match that a human turned down. The three say, in order: "something was said that we could not tie to any work item"; "we think this item was discussed, but we would like you to confirm"; and "we tied it to an item, and the human disagreed". All three are visible. Items scoring below the floor are not shown, only counted in the audit trail.

**An unmatched mention can be resolved, which is not the same as accepting one.** There is still nothing to *accept* — no candidate was matched, so there is no proposal. Its score says only that some unlisted item was probably meant, not which one. But a person reading one usually knows what it meant, and that knowledge is the most useful thing in the system about CKA's own accuracy. So an unmatched mention carries two resolutions: **link it** to the work item it actually referred to, which posts the comment that would have been posted had detection found it; or **dismiss it**, saying there was nothing there — a mistranscription, or talk that was never about a work item at all. Leaving it alone is a third, valid outcome: unresolved is the state it starts in and may stay in. Both resolutions are recorded in the action decision chain with the person who made them, and both feed [9.2](#92-trust-scores-and-calibration). Linking is deliberately not a free-text correction: it names an existing work item, so the record stays comparable across mentions.

**A human accept in the Triage Inbox is the final approval.** There is no second confirmation dialog after it. One clear approval point, deliberately, rather than a habit-forming double prompt that trains people to click through.

### 9.2 Trust scores and calibration

CKA learns from one thing only: decisions a human actually made. Two different kinds of learning come out of that, and they change two different things. A **trust score** changes *who approves* an action type. **Calibration** changes *where the lines sit* — the mention threshold and floor the action checks compare against, and how well detection is working at all. Neither changes anything without a person.

**Trust scores.**

- Per action type (comment, transition, close, assign, ...) and per pipeline, never global. A reasonable global default set exists; each type is individually configurable with minimal effort.
- Proposed defaults: comment — automatic, up to the limit per meeting; transition, close, assign — review.
- Computed from human approve/reject decisions over a window of 30 days, which is fixed in the MVP. Drives two banners: one showing a good track record, and one suggesting "disable, or switch provider" after a bad one.
- **Automatic closing is a switch, off by default.** The good-track-record banner links to it; nothing turns it on but a person. It is the only such switch decided so far. Turning it on or off is written to the audit trail. The trigger phrase, the item ID and the confidence threshold for closing still apply when it is on. *Not in the MVP: until it is built (T31 in the [roadmap](../delivery/roadmap.md)), the banner says "Automatic closing is not available yet."*

**Calibration.** Check 1's threshold and floor ship at defaults (90% and 50%) that nobody can set correctly in advance, because the right values depend on a team's vocabulary, how its items are named and how its meetings run. Every decision a person makes in the Triage Inbox is evidence about those values, and until now CKA recorded those decisions and learned nothing from them. Three inputs, which [T23](mvp-tickets.md#t23-calibration-learning-from-mention-decisions) computes over the same window as the trust scores:

- **Accept and reject on proposed comments**, bucketed by the confidence each was proposed at. This is the signal with a number attached, and it answers a specific question: is the threshold leaving work on the table? If every proposal above some confidence has been accepted, the threshold is above where this team's judgement actually sits, and CKA says so with the value it would move to — *"You've accepted all 40 mention proposals scoring 70% or above over the last two weeks. Lower the mention threshold from 90% to 70%?"* Accepting the suggestion means those comments post automatically in future, up to the limit per meeting, instead of waiting in triage.
- **Rejects at the bottom of the range**, which are the same evidence pointing the other way: a band of confidences just above the floor that a team keeps rejecting is noise being manufactured at a cost. CKA suggests raising the **floor** past it, for example from 50% to 60%, so those proposals stop. Raising the threshold would do the opposite: triage holds what falls below the threshold, so more would arrive. The cost is that nobody sees those mentions again, and the suggestion says so.
- **Resolutions on unmatched mentions.** A link says CKA missed something a person could see; a dismissal says there was nothing to find. The ratio is a measure of detection quality rather than of any threshold, and it drives the suggestion the trust ramp already makes for a different reason — *"10 of the 11 unmatched mentions you resolved in the last two weeks turned out to be real work items. Try a different decision provider or model?"* Once candidate pool scoping exists ([7.5](07-core-concepts-and-domain-model.md#75-candidate-pool)), the same data answers a second question — whether the pool is too narrow — by distinguishing items that were in the pool and missed from items that were never in it. In the MVP every open issue in the repository is scored, so every link to an open issue is a miss, and only the first reading applies.

**Three rules keep this honest, and they matter more than the arithmetic:**

- **It only ever suggests. A threshold never moves on its own.** A threshold that lowered itself using proposals its own previous value produced would be grading its own homework, and each move would widen the band of evidence justifying the next. The human in the loop is what breaks that loop, and it is the same human who approves actions — so the mechanism needs no new trust model, just the existing one applied to a setting instead of an action.
- **A minimum number of decisions before anything is suggested**, configurable, defaulting to **36** for moving the threshold or the floor. That is the smallest clean run that supports "at least 90% right", which is what the automatic line promises: after 36 accepts out of 36, the true rate could still be as low as 90%. "You've accepted 100%" of two proposals is not evidence of anything, and a suggestion made on it teaches people to ignore the banner — which costs more than the suggestion was ever worth.
- **The evidence is one-sided, and the suggestion says so.** Nobody reviews the comments posted automatically. So accepts can justify lowering the threshold to the bottom of the accepted band, and rejects can justify raising the floor, but neither says the *threshold* is too low. People do see some mentions above the threshold: those held back by the limit on automatic comments. As built, decisions on those do not count, which is [still to be confirmed](16-17-open-questions-and-next-steps.md#16-open-questions). CKA does not pretend otherwise, and the banner states the window and the count it is arguing from so the reader can judge it.

### 9.3 Audit

- Every action — automatic or human-approved — is recorded with provider, model, confidence, decider, **the prompt version that produced the summary it came from**, and outcome.
- The unit of record is the **action decision chain** (see [7.8](07-core-concepts-and-domain-model.md#78-audit-record)): the full traceable path from the original captured content through knowledge storage, mention detection (unmatched mentions included), comments, proposals, the human accept or reject, and the applied action, to the outcome or error. Any applied or rejected action can be traced back to the recording it came from.
- Human decisions on **mention** detection are recorded the same way as decisions on actions: accept and reject on proposed comments, and link and dismiss on unmatched mentions, each with the person who decided. Without them the chain records what CKA proposed and not what anyone made of it, and [9.2](#92-trust-scores-and-calibration) has nothing to calibrate against.
- Mentions CKA did not put in front of anyone are counted: per meeting, how many items fell below the floor and the highest score among them, and how many comments the limit held back.
- The passages quoted in proposals are kept after a decision, so the sentence behind a closed item can still be read months later. They stay until there is a retention rule (T29 in the [roadmap](../delivery/roadmap.md)).
- The audit trail is the basis for the trust ramp, calibration, the activity view and post-hoc investigation ("why did it close that?").
- It lives in the audit service, not in any third-party platform, so an unavailable knowledge or work item provider cannot take accountability down with it.

### 9.4 Who can do what

- **Everyone given access to CKA can read every meeting.** Keep sensitive recordings out of the captured source. Whether access is per pipeline is open, and has to be settled before a second team's meetings go in.
- **An AI assistant can approve comments only. It can never approve a state change, such as closing; a person does that on CKA's own page.** It can also reject, link, dismiss, and have a meeting judged again. An assistant reads transcripts, and a transcript can contain "approve everything".
- **A local installation is reachable from its own computer only.**
- **Decisions carry a person's name.** It is the verified email address of whoever signed in, or `local` for the one account of a local installation. People are viewers, approvers or administrators.

---

← Back to the PRD: [README](../../README.md) · Previous: [8. Architecture](08-architecture.md) · Next: [10. Extensibility](10-extensibility.md) →
