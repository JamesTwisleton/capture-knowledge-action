# Capture-Knowledge-Action

**Product Requirements Document — Draft v0.9.12 for review**

| | |
|---|---|
| Author | James Twisleton |
| Date | 18 September 2026 |
| Status | Draft — prototyped; seeking feedback on the product statement, user journeys and prototype before building |

*"Capture-Knowledge-Action" (CKA) is a working title. An initial search found no product using this exact name; a trademark and domain check is still to do.*

**▶ [See the product site](https://jamestwisleton.github.io/capture-knowledge-action/)** — the value proposition in plain language, linking through to a click-through demo of journeys J1, J4, J5 and J7 with fabricated data. No install required.

**▶ [Set CKA up](docs/setup.md)** — from nothing to your first meeting, on your own computer.

---

## How to review this document

This is a product statement first and a technical design second. The most valuable feedback is on Sections 1–6, kept together below: is the problem real, is the gap real, and do the user journeys make sense? Section 7 onwards describes the intended implementation, grounding the journeys in something buildable, and lives as separate linked pages in [`prd/`](docs/prd/) — see [Further documentation](#further-documentation) at the end of this page for the full list. Diagrams are written in Mermaid (a plain-text format for diagrams that GitHub renders automatically). Every diagram carries its own black-background, white-text colour scheme and generous spacing, so it renders the same way in any viewer. Technical terms and acronyms are explained the first time they appear.

> [!WARNING]
> **DATA SENSITIVITY — READ BEFORE YOU SET ANYTHING UP**
>
> This product sends meeting transcripts and documents to whichever LLM providers you configure (LLM: large language model — the kind of AI behind tools like ChatGPT, Gemini and Claude), **and to whichever decision provider you configure** — Jev (TypeSafe AI) also receives transcript segments and candidate work item text in order to score them. Transcripts routinely contain names, project details, commercial information and occasionally conversations about people and personnel matters. **Before enabling any cloud LLM or decision provider, confirm that your organisation permits that data to be sent to that provider.** The expected setup is your organisation's own contracted LLM. **CKA cannot use a local model yet:** the only LLM provider built so far is Anthropic's Claude, so every transcript leaves your infrastructure. This warning appears in the setup wizard, the documentation and the landing page, and must be acknowledged before an LLM or decision provider is enabled.

---

## 1. Product statement

Capture-Knowledge-Action is an open-source framework that turns meeting recordings and documentation into automated workflow actions. It is designed so that no single vendor's AI, knowledge base, ticketing, messaging or cloud stack is built in.

You assemble a stack from the providers you already have (or want): a meeting capture source; a knowledge store (an offline Markdown vault, an LLM-readable knowledge base, or a hosted platform such as Confluence); a work item tracker; one or more LLMs; an event bus (the messaging backbone that carries events between the parts of the system); and an audit database. CKA orchestrates the flow between them, and is designed so that any one can be swapped without rewriting the rest. [Section 2](#2-the-gap) says what exists today. It is deliberately conservative: it comments on its own, up to a limit per meeting, but only changes state when a human has asked it to in plain words and a calibrated decision model is confident enough — and it earns the right to act autonomously by proving itself in review first.

**In one line:** Turn your knowledge into action automatically, with the tools you already know.

## 2. The gap

**The pattern.** Turning meetings into notes and ticket updates is already on sale, and not only inside one vendor's suite. [note1](https://note1.ai/integrations/github) comments on the matching GitHub issue with the speaker's words. [Tactiq](https://tactiq.io/tickets) matches a meeting to tickets in four trackers and asks before it writes. [Loom](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/) suggests changes to Jira tickets, from [Google Meet, Teams and Zoom](https://support.atlassian.com/loom/docs/set-up-automated-meeting-recording/) meetings. A team can also build its own flow in [n8n](https://docs.n8n.io/build/integrate-ai/ai-examples/human-in-the-loop-for-tools), choose which steps a person must approve, and [run it on its own server](https://docs.n8n.io/deploy/host-n8n/community-edition-features). [Verbatim](https://github.com/qatcod/verbatim), a small open-source project you run yourself, creates GitHub, Jira and Linear issues that carry the words they came from, lets people confirm or dismiss what it found in Slack, and can use a local model.

**The observation.** Mixing vendors is therefore **not** a gap. What is left is narrow. We did not find one product, among these, that you can run yourself, that comments on and closes the tickets you already have, and that keeps one record of the words, the score, the model and the decision for each change it proposes. This is a small gap, our search was not thorough, and nothing here shows yet that anybody has asked for it. (From the makers' own pages, read on 24 and 25 December 2026; no product was tried.)

**What already exists.** Other open-source meeting tools (for example Meetily and anarlog) have solved swappable LLM providers and local-first transcription well; their platform integrations — Confluence, Jira and equivalents — are thin or still on the roadmap. Separately, LLM gateways (LiteLLM, LangChain4j and others — a gateway is a single library or service that talks to many model providers through one interface) have fully solved provider-agnostic model access, routing and per-call cost tracking. CKA uses such a gateway, and concentrates on deciding what to change and recording why.

**What exists today:** Google Meet for capture, a Markdown vault for knowledge, GitHub Issues for work items, Claude for summaries, and Claude or Jev for decisions, with RabbitMQ and SQLite underneath. A person approves every close. No other provider named in this document is built: Confluence, Jira and a local model are on the [roadmap](docs/delivery/roadmap.md). Only the decision step has two providers and can switch between them. Swapping any other is designed for, not shown. How often CKA picks the right ticket has not been measured, and anyone who can write to its database could change the record unnoticed.

## 3. What CKA is — and is not

### It is

- A provider-agnostic orchestration framework with three composable stages: **Capture**, **Knowledge**, **Action**.
- A safe action layer: passive mentions produce comments; state changes require a spoken trigger phrase, a calibrated decision, and (initially) human approval.
- An onboarding experience: a wizard that gets you from zero to a working pipeline, using OAuth (the standard "log in with Google / Microsoft" authorisation flow, which lets an app act on your behalf without ever seeing your password) rather than manual admin-console work wherever the platform allows it.
- A cost and provider dashboard that shows what each provider and model is costing you, and what the same work would cost elsewhere.
- **An AI assistant can work with CKA through MCP** (Model Context Protocol, the open standard by which an AI assistant finds and calls outside tools). An assistant you connect can read what waits for review, why CKA decided what it did, the stored notes and CKA's status. It can approve or reject a comment, but only a person can approve closing a ticket. The design also covers the other direction, where a provider is itself an MCP server. That is not built: CKA cannot connect to one today. See [8.1](docs/prd/08-architecture.md#81-overview).
- Deployable to your own cloud from a Git repository, with infrastructure-as-code (your cloud setup written as files that can be versioned and reproduced, rather than clicked together by hand) for each major cloud.
- Open source, and built to be extended.

### It is not

- **An LLM gateway.** CKA consumes LangChain4j / LiteLLM (or equivalent) for model routing, provider abstraction and per-call cost calculation rather than reimplementing them.
- **A meeting bot or transcription engine.** Transcription is delegated to the configured provider — and skipped entirely when the meeting platform already provides a transcript.
- **A replacement for your knowledge base or your work tracker.** These are two different stages, not one vendor. On the Knowledge side, CKA is designed to write to whatever store you choose — an offline wiki or a knowledge base built to be read by LLMs is a first-class option (see [7.3](docs/prd/07-core-concepts-and-domain-model.md#73-the-offline-knowledge-store)), alongside Confluence, Notion and the like. On the Action side, it is designed to comment on and update work items in Jira, Azure DevOps, GitHub Issues or anything else. Today it writes to a Markdown vault and GitHub Issues. It replaces neither.
- **Autonomous by default.** It becomes autonomous, per action type, only once you allow it to.

## 4. Who it is for

- **Engineering and delivery teams** who want meetings to become searchable knowledge and tracked work automatically, on the tooling they already have.
- **Platform and enablement teams** who need to run this on their own cloud, with their own contracted LLM, under their own data policies.
- **Integrators** who work with organisations that have different stacks and want to add this capability without rebuilding it for each one.
- **Open-source developers** who want to add a provider for their tool of choice.

## 5. Guiding principles

1. **Everything meaningful is a provider.** Capture, knowledge, work items, LLMs, decision models, code hosting, event bus, audit storage, notifications and cloud are all swappable behind capability-based interfaces. Categories are named by capability ("work item provider"), never by vendor ("Jira provider").
2. **Don't reinvent the wheel.** At every stage we check whether something already exists; where it does (LLM gateways, transcription, design tooling) we consume it. This is a standing rule for the project, not a one-off check.
3. **Conservative by design.** The system pushes precision back onto the user rather than trying to be clever about inferring intent. Low-risk actions are automatic; anything that changes state needs an explicit, deliberate instruction.
4. **Earn trust, don't assume it.** Mutating actions start in human review. The system measures its own accuracy against human decisions and shows its track record beside a switch for auto-approval — and, just as readily, offers to switch provider or switch itself off when it keeps getting things wrong.
5. **Honest about limitations.** Known weaknesses (audio reliability, provider semantic differences, untested deploy paths, ballpark costs) are documented and surfaced in the user interface (UI), not hidden.
6. **Sensible defaults, minimal configuration.** Setup should be easy; every default should be reasonable; every default should be overridable.
7. **Auditable.** Every action, decision, approval and failure is recorded in one authoritative place that does not depend on any third-party platform being available.

## 6. User journeys

J1 is the golden path. J2 and J3 are independently valid entry points: the stages are composable, not a fixed pipeline. J4–J7 are the supporting journeys that make J1 safe and usable.

### J1 — Golden path: Meeting → Knowledge → Actions

**Example organisation (illustrative):** Microsoft Teams for meetings, an organisation-contracted OpenAI for LLM work, Confluence as the knowledge store, Jira for work items. Any other combination is designed to work the same way. (The public demo may deliberately use a different combination — for example an offline Markdown vault as the knowledge store and GitHub Issues as the work item provider — to demonstrate that the framework is genuinely agnostic.)

1. A meeting happens on Teams and is recorded. The recording lands where the capture provider can see it (see J4).
2. The capture provider raises a "content captured" event, attaching the platform's own transcript — and, where the platform produces one, the platform's own summary — if it produced them. CKA assigns the item a content type (see [7.6](docs/prd/07-core-concepts-and-domain-model.md#76-content-types-and-summary-prompts)) — for a meeting, its meeting type.
3. The LLM provider consumes that event. If the meeting platform already supplied a transcript — Google Meet and Microsoft Teams both can — CKA uses it and skips transcription; otherwise the LLM provider transcribes the recording. It then summarises using the prompt for its content type: a stand-up is summarised very differently from a ticket refinement session. Where the platform supplied its own summary as well as a transcript, both are used together as input. **Summarising is the whole of the LLM's job here — it never extracts work item IDs** (see step 8).
4. The LLM provider publishes a **"content summarised"** event and its work is done. It does not write to the knowledge provider, or call it, or know which one is configured.
5. The knowledge provider consumes that event and writes the summary and a link to the recording to its store (Confluence in this example), where the organisation's search and AI tooling can index them. The Markdown vault also keeps the full transcript. On Confluence that is a setting, off by default, because everyone with access to the space can read the page.
6. The write completes and the knowledge provider publishes a **"knowledge stored"** event. This is the seam between the Knowledge and Action stages: everything from here on is triggered by that event, never called directly by the orchestrator or by the LLM step. That is what lets either stage be swapped, or run on its own (J2, J3), or be driven by knowledge written some other way.
7. The Action stage consumes the event. The work item provider supplies a **scoped candidate pool** — for example, items on the team's board modified in the last two weeks (configurable; see [7.5](docs/prd/07-core-concepts-and-domain-model.md#75-candidate-pool)). Only open items are scored.
8. Jev reads the transcript passage by passage. For each passage it answers one yes/no question per open item in the pool — does this passage discuss this item? — and one more: does it refer to an item that is not listed? Each answer is a confidence of its own, so two items in one sentence can both score high. The summary is not judged: a model wrote it, so nobody said what is in it. This is one step, not two: there is no separate ID-extraction pass to keep in sync with it, which is exactly what makes it tolerant of mistranscribed item IDs (an item's reference number, such as PROJ-1234) where brittle exact-text matching is not. Four outcomes follow:
   - Items at or above the mention threshold (default 90%, configurable) are commented on (step 9).
   - Items from the **mention floor** (default 50%) up to the threshold become **proposed comments** in the Triage Inbox for a human to confirm.
   - Items below the floor are ignored; the audit trail records how many, and the highest score among them.
   - A reference to an item that is not listed, scoring at or above the floor, is recorded as an **unmatched mention**, written to the audit trail and surfaced in the front end, where it can be linked to the item it meant or dismissed as nothing.

   Those human decisions — on proposals and on unmatched mentions alike — are what the threshold and the floor are later calibrated against (J5).
9. CKA posts a comment on each item at or above the threshold: "This item was discussed in [meeting], captured on [date] — [where the knowledge page is]". No trigger phrase is needed; commenting is a low-risk action. What was said is quoted only if a setting is turned on. CKA posts at most 10 automatic comments per meeting (configurable), highest confidence first; the rest wait in the Triage Inbox, and the audit trail records how many were held back.
10. Where a participant used the team's trigger phrase with an explicit item ID ("For the rubber duck: please close PROJ-1234"), that segment is passed to Jev to classify whether a mutating action was requested against that item, and with what confidence. This happens for any open item scoring at or above the floor (50% by default); it does not need an automatic comment first.
11. If automatic approval has been switched on for that action type and confidence clears the threshold, the action is applied (for example, the item is transitioned to Done). Otherwise it is placed in the Triage Inbox for a human to accept or reject. If CKA is less than 50% sure that a change was asked for, nothing is proposed and only the audit trail records it. The switch is off by default, so every state change goes past a human unless someone has deliberately turned it on (J5). In the MVP it does not exist yet, so every state change waits for a person. **Accepting in the Triage Inbox is the final approval — there is no second confirmation dialog after it.**
12. Every step — capture, transcription, storage, detection (including unmatched mentions, and how many items were ignored or held back), comment, decision, approval, action — is written to the audit service, together with which provider and model performed it and which prompt version produced the summary. The full traceable record from the original recording to whatever was applied is the **action decision chain** (see [7.8](docs/prd/07-core-concepts-and-domain-model.md#78-audit-record)).

```mermaid
---
title: J1 golden path, meeting to knowledge to actions
---
%%{init: {"theme":"base","themeVariables":{"background":"#000000","fontSize":"20px","primaryColor":"#000000","primaryTextColor":"#ffffff","primaryBorderColor":"#ffffff","lineColor":"#6e6e6e","textColor":"#ffffff","titleColor":"#6e6e6e","actorBkg":"#000000","actorBorder":"#ffffff","actorTextColor":"#ffffff","actorLineColor":"#6e6e6e","signalColor":"#6e6e6e","signalTextColor":"#6e6e6e","labelBoxBkgColor":"#000000","labelBoxBorderColor":"#ffffff","labelTextColor":"#ffffff","loopTextColor":"#ffffff","noteBkgColor":"#000000","noteTextColor":"#ffffff","noteBorderColor":"#ffffff","activationBkgColor":"#000000","activationBorderColor":"#ffffff","sequenceNumberColor":"#000000"},"sequence":{"wrap":true,"width":240,"height":80,"actorMargin":70,"messageMargin":50,"boxMargin":20,"noteMargin":16,"actorFontSize":20,"actorFontWeight":"bold","messageFontSize":18,"noteFontSize":16},"themeCSS":"svg{background:#000000 !important;}"}}%%
sequenceDiagram
  autonumber
  participant M as Capture provider
  participant C as CKA core
  participant B as Event bus
  participant L as LLM provider
  participant K as Knowledge provider
  participant W as Work item provider
  participant J as Jev
  participant U as Human reviewer
  M->>C: Content captured, with the platform transcript and summary if there are any
  C->>C: Assign content type (rule, manual, or Jev)
  C->>B: Publish content captured
  B->>L: Content captured
  L->>L: Transcribe, only if no transcript was supplied
  L->>L: Summarise with the content-type prompt, no ID extraction
  L->>B: Publish content summarised
  Note over B: The LLM provider never calls the knowledge provider
  B->>K: Content summarised
  K->>K: Store summary and recording link, and the transcript if the store is set to keep it
  K->>B: Publish knowledge stored
  Note over B: The Action stage starts from this event, not from a direct call
  B->>C: Knowledge stored
  C->>W: Fetch the scoped candidate pool
  W-->>C: Candidate work items
  C->>J: For each transcript passage, one yes/no question per open item, plus one for an item not listed
  J-->>C: A separate confidence for each question
  C->>C: Below the floor, ignore and count. Not listed, record an unmatched mention
  C->>W: At or above the threshold, comment with the page link, at most 10 per meeting
  C->>U: Between floor and threshold, or past the limit, propose the comment in the Triage Inbox
  C->>J: Trigger-phrase segments naming an item at 50% or above: was an action requested?
  J-->>C: Decision and confidence
  alt Automatic approval switched on and confidence clears the threshold
    C->>W: Apply the action, e.g. transition to Done
  else Review required
    C->>U: Add proposal to the Triage Inbox
    U-->>C: Accept or reject, accepting is the final approval
    C->>W: Apply if accepted
  end
  Note over C: Every step is written to the audit service with provider, model, prompt version and decider
```

### J2 — Capture → Knowledge only

A team just wants every meeting recording transcribed, summarised and stored in their knowledge provider so it becomes searchable. No work item integration, no Jev, no actions. Steps 1–6 of J1, then stop: the "knowledge stored" event is still published, and with no Action stage configured nothing consumes it. Because the knowledge provider can be an entirely offline Markdown vault (see 7.3), the notes can stay on your own disk. Today the summary still needs Claude, so the transcript is sent to Anthropic. With a local model, which is not built, this journey would need no hosted service beyond the meeting platform.

### J3 — Knowledge → Action only

A team already has knowledge written down — hand-written meeting notes, decision records, existing wiki pages — and wants work item actions driven from it. Documents are captured directly from the knowledge provider or uploaded, given a document content type (see [7.6](docs/prd/07-core-concepts-and-domain-model.md#76-content-types-and-summary-prompts)), and then steps 7–12 of J1 apply. (J1 judges a transcript only. Which text is judged in a document, which has none, is [not decided](docs/prd/16-17-open-questions-and-next-steps.md#16-open-questions).) No meeting recording is involved. Because the Action stage is driven entirely by the "knowledge stored" event, this journey needs no special-casing: anything that writes knowledge and publishes the event starts it.

### J4 — Setup wizard

The wizard takes a user from an empty install to a running pipeline with as little manual admin work as possible.

> [!NOTE]
> **MVP:** the web wizard described here is the target design and is **deferred**. For the MVP it is replaced by a terminal wizard: `./setup.sh` checks prerequisites (Docker and so on), asks for each credential with inline instructions and the required scopes, and stores each credential in a file of its own in `app/data/secrets/` and the other settings in `.env`; `./start.sh` runs Docker Compose. There is no separate doctor script — the setup guide lists the requirements. See [`prd/mvp-tickets.md`](docs/prd/mvp-tickets.md) T20. When a setup page is built in CKA, the script stops asking questions, so there is only ever one place to enter a credential.

1. **Choose providers per category.** Meeting capture, knowledge (an offline vault or a hosted platform), work items, LLM (cloud or local), decision model, event bus, audit store, notifications, and optionally code hosting. Each category lists the available implementations.
2. **Authorise.** "Log in with Google / Microsoft / Atlassian / GitHub". CKA requests only the scopes (permissions) it needs and obtains tokens so it can perform setup on the user's behalf. *In the MVP the user brings their own Google OAuth app, **published** or made for personal use only, rather than left in "Testing" status — an unpublished app's refresh tokens expire after 7 days. The client ID and secret go in files in `app/data/secrets/`; `./setup.sh` runs the consent flow once and stores the resulting refresh token, from which the core mints access tokens and refreshes them silently. The user creates and publishes the OAuth app and creates a GitHub personal access token by following the setup guide, rather than the wizard doing it on their behalf. The public demo uses the author's own published OAuth app.*
3. **Capture set up on your behalf.** Depending on the platform: create or nominate a service account that creates or is invited to meetings so recordings land in a predictable place; or watch a folder (for example a OneDrive or Google Drive folder) for new recordings — folder-based capture works by **polling** the folder on an interval, since push notifications need a publicly reachable webhook. Where the platform's API (application programming interface — the way one piece of software talks to another) cannot do this, the wizard generates precise step-by-step instructions for the human to follow instead. The wizard also detects whether the platform supplies its own transcripts. Only new recordings are processed by default: if the source already holds older ones, the wizard says how many and offers to include them. *The MVP has no such check: it processes every recording already in the folder, so start with an empty one.*
4. **Content types and summary prompts.** Review the default prompt for each starting meeting type (stand-up, ticket refinement, sprint planning, retrospective) and the general fallback; edit them, or add your own meeting and document types. Set the rules that assign a type to captured content (see [7.6](docs/prd/07-core-concepts-and-domain-model.md#76-content-types-and-summary-prompts)).
5. **Team trigger phrase.** Set the canonical phrase — a "wake word" for actions. Guidance shown in the UI: choose something distinctive that will survive imperfect audio, and always say the item ID in the same sentence. *In the MVP the phrase is set by env var, asked for by `./setup.sh`.*
6. **Candidate pool scope.** Current sprint / team board items modified in the last N days / all open items in the project. The wizard explains that items outside the pool are not scored.
7. **Trust defaults.** Accept sensible per-action-type defaults (comments automatic; transitions and closures in review) or tune them.
8. **Audit store.** SQLite (a zero-setup, single-file database) is configured by default with no extra work; any SQL database can be substituted (SQL is the standard relational database language — Postgres, MySQL and SQLite all speak it).
9. **Test run.** Capture a short test meeting or upload a document and watch it flow through to the Triage Inbox.

Throughout, a **connection tester** shows the live status of each configured provider — every provider exposes a health check for exactly this purpose. It is the one part of the wizard built in the MVP: the front end's provider health dashboard is written as reusable scaffolding that the web wizard later adopts, rather than as throwaway UI.

The data-sensitivity warning is shown at the LLM and decision provider steps and must be acknowledged.

```mermaid
---
title: J4 setup wizard
---
%%{init: {"theme":"base","themeVariables":{"background":"#000000","fontSize":"20px","primaryColor":"#000000","primaryTextColor":"#ffffff","primaryBorderColor":"#ffffff","secondaryColor":"#000000","secondaryTextColor":"#ffffff","secondaryBorderColor":"#ffffff","tertiaryColor":"#000000","tertiaryTextColor":"#ffffff","tertiaryBorderColor":"#ffffff","lineColor":"#6e6e6e","textColor":"#ffffff","mainBkg":"#000000","nodeBorder":"#ffffff","nodeTextColor":"#ffffff","clusterBkg":"#000000","clusterBorder":"#ffffff","titleColor":"#6e6e6e","edgeLabelBackground":"#000000"},"flowchart":{"nodeSpacing":70,"rankSpacing":90,"padding":24,"curve":"linear"},"themeCSS":"svg{background:#000000 !important;}"}}%%
flowchart TB
  S1["1 · CHOOSE PROVIDERS<br/>one implementation per category"] ==> S2["2 · AUTHORISE<br/>log in with Google, Microsoft,<br/>Atlassian or GitHub via OAuth"]
  S2 ==> S3["3 · CAPTURE SET UP FOR YOU<br/>service account or folder watch;<br/>detects platform transcripts"]
  S3 ==> S4["4 · CONTENT TYPES AND PROMPTS<br/>review the starting set,<br/>edit, or add your own"]
  S4 ==> S5["5 · TRIGGER PHRASE<br/>the team wake word for actions"]
  S5 ==> S6["6 · CANDIDATE POOL<br/>sprint, recent items, or all open"]
  S6 ==> S7["7 · TRUST DEFAULTS<br/>comments automatic,<br/>state changes in review"]
  S7 ==> S8["8 · AUDIT STORE<br/>SQLite by default,<br/>any SQL database"]
  S8 ==> S9["9 · TEST RUN<br/>one capture, end to end"]
  classDef default fill:#000000,stroke:#ffffff,stroke-width:2px,color:#ffffff
  linkStyle default stroke:#6e6e6e,stroke-width:3px
```

### J5 — Triage Inbox, the trust ramp and calibration

1. Two kinds of proposal appear in the **Triage Inbox**. Proposed mutating actions: "Jev proposes closing PROJ-1234 (confidence 94%) based on [transcript excerpt] — Accept / Reject". And proposed comments, where a mention scored between the floor (50%) and the threshold (90%), or was held back by the limit on automatic comments: "Jev thinks PROJ-5678 may have been discussed (confidence 71%) — Accept / Reject". Every proposal shows its confidence and which provider and model produced it, so a bad provider is visible and attributable rather than "the app got it wrong".
2. The user accepts or rejects — individually, or with an **accept all** that covers the comments only. With nine comments and one close waiting, the button reads "Accept 9 comments", and the close stays until someone decides it. Accepting is the final approval; there is no second confirmation dialog. Both outcomes are written to the action decision chain and feed the trust score for that action type.
3. When the approval rate for an action type stays high over a window (for example 100% over two weeks), CKA shows the track record: "You've accepted every proposed closure for two weeks." The banner links to a switch for automatic closing, which is **off by default**. Turning it on or off is recorded in the audit trail, and so is everything it closes.
4. The converse is equally important. When the rejection rate stays high, CKA suggests: "You've rejected most proposed closures this month. This is costing you money in LLM calls. Disable this action type, or switch the provider or model making these decisions?"
5. Trust is tracked **per action type, never globally**: a team can fully trust "comment" while never auto-approving "close".
6. **The same learning is applied to the confidence threshold itself.** Steps 3 and 4 change *who approves* an action; this changes *where the lines are*. Proposed comments are the evidence, because each one carries the confidence it was proposed at: when every proposal above some score has been accepted over the window, CKA suggests moving the threshold to meet the team's own judgement — "You've accepted all 40 mention proposals scoring 70% or above over the last two weeks. Lower the mention threshold from 90% to 70%?" Accepting means those comments post automatically in future, up to the limit per meeting, rather than queueing for review. It takes at least 36 decisions (configurable) before CKA suggests moving a line. Proposals that keep being *rejected* at the bottom of the range argue for raising the **floor**, for example from 50% to 60%, so that they stop appearing. Raising the threshold instead would send more to triage.
7. **Unmatched mentions become evidence too, once there is something to decide about them.** A reference that matched no work item has nothing to accept — but the person reading it usually knows what it meant, so it can be **linked** to the real item (posting the comment detection missed) or **dismissed** as nothing. The ratio measures detection quality rather than any threshold: "10 of the 11 unmatched mentions you resolved in the last two weeks turned out to be real work items. Try a different decision provider or model?"
8. **A threshold never moves on its own.** Every one of these is a suggestion with the window and the count it is arguing from, and none is acted on without a person. A threshold that lowered itself using proposals its own previous value produced would be grading its own homework.

*In the MVP: individual accept, individual reject, accept all comments, linking and dismissing unmatched mentions, every outcome recorded in the audit chain with the confidence it was decided against, and the banners at steps 3, 4, 6 and 7 once there is enough decision history to argue from. The banners at steps 3 and 4 show the track record only, because the MVP has no switch to approve automatically or to disable an action type: step 3's says "Automatic closing is not available yet." The demo recording deliberately contains a wrong ticket number so that a misclassification is proposed and the reject path is shown, not only the happy path.*

```mermaid
---
title: J5 trust ramp, tracked per action type
---
%%{init: {"theme":"base","themeVariables":{"background":"#000000","fontSize":"20px","primaryColor":"#000000","primaryTextColor":"#ffffff","primaryBorderColor":"#ffffff","secondaryColor":"#000000","secondaryTextColor":"#ffffff","secondaryBorderColor":"#ffffff","tertiaryColor":"#000000","tertiaryTextColor":"#ffffff","tertiaryBorderColor":"#ffffff","lineColor":"#6e6e6e","textColor":"#ffffff","mainBkg":"#000000","nodeBorder":"#ffffff","nodeTextColor":"#ffffff","clusterBkg":"#000000","clusterBorder":"#ffffff","titleColor":"#6e6e6e","edgeLabelBackground":"#000000"},"flowchart":{"nodeSpacing":90,"rankSpacing":110,"padding":24,"curve":"linear"},"themeCSS":"svg{background:#000000 !important;}"}}%%
flowchart TB
  START(("START")) ==> REVIEW
  REVIEW["REVIEW MODE<br/>every proposal waits<br/>for a human decision"]
  REVIEW ==>|"approvals stay high<br/>over the window"| ON["TRACK RECORD SHOWN<br/>with a link to the<br/>automatic approval switch,<br/>off by default"]
  REVIEW ==>|"rejections stay high<br/>over the window"| OFFQ["SUGGESTION<br/>disable this action type,<br/>or switch provider or model?"]
  ON ==>|"switched on"| AUTO["AUTO-APPROVE<br/>actions apply without review,<br/>still fully audited"]
  ON ==>|"left off"| REVIEW
  AUTO ==>|"switched off,<br/>or accuracy drops"| REVIEW
  OFFQ ==>|"disable"| OFF["DISABLED<br/>no proposals for<br/>this action type"]
  OFFQ ==>|"switch provider<br/>or model"| REVIEW
  OFF ==>|"re-enable"| REVIEW
  classDef default fill:#000000,stroke:#ffffff,stroke-width:2px,color:#ffffff
  linkStyle default stroke:#6e6e6e,stroke-width:3px
```

### J6 — Failure handling

1. A provider call fails (timeout, rate limit, outage, or a rejected credential) and exhausts its retry policy.
2. The affected action is recorded in the **Outbox** as failed, with the provider and error, and is shown as a **distinct failed state** — alongside pending and done — in the activity log and the front end. It is written to the action decision chain with the provider and the error.
3. The user is notified through their configured notification provider (email by default).
4. From the Outbox the user can retry, switch provider or model, or dismiss. Switching is offered only where another provider can do the same job on the same thing: Jira cannot close a GitHub issue. Otherwise it is greyed out, with the reason. Nothing stalls silently, and nothing is lost.

*In the MVP: the failed state, retry and dismiss are built. Switch provider is built for a meeting that could not be judged. A failed GitHub action offers only retry and dismiss, because the MVP has no second provider that could do it. Notification delivery (step 3 — email, Slack) is **not** — the visible failed state in the front end is the notification. The demo shows this by setting the GitHub token to nonsense.*

```mermaid
---
title: J6 failure handling
---
%%{init: {"theme":"base","themeVariables":{"background":"#000000","fontSize":"20px","primaryColor":"#000000","primaryTextColor":"#ffffff","primaryBorderColor":"#ffffff","secondaryColor":"#000000","secondaryTextColor":"#ffffff","secondaryBorderColor":"#ffffff","tertiaryColor":"#000000","tertiaryTextColor":"#ffffff","tertiaryBorderColor":"#ffffff","lineColor":"#6e6e6e","textColor":"#ffffff","mainBkg":"#000000","nodeBorder":"#ffffff","nodeTextColor":"#ffffff","clusterBkg":"#000000","clusterBorder":"#ffffff","titleColor":"#6e6e6e","edgeLabelBackground":"#000000"},"flowchart":{"nodeSpacing":80,"rankSpacing":100,"padding":24,"curve":"linear"},"themeCSS":"svg{background:#000000 !important;}"}}%%
flowchart TB
  A["PROVIDER CALL FAILS<br/>timeout, rate limit or outage"] ==> R{"RETRY POLICY<br/>EXHAUSTED?"}
  R ==>|"no"| B["RETRY WITH BACKOFF"]
  B ==> A
  R ==>|"yes"| O["OUTBOX<br/>failed action recorded with<br/>provider and error"]
  O ==> N["NOTIFY THE USER<br/>via the configured<br/>notification provider"]
  N ==> U{"USER<br/>DECIDES"}
  U ==>|"retry now"| U1["RETRY"]
  U ==>|"switch"| U2["SWITCH PROVIDER<br/>OR MODEL<br/>only where another<br/>can do the job"]
  U ==>|"dismiss"| U3["DISMISS"]
  O -.-> AUD[("AUDIT SERVICE")]
  classDef default fill:#000000,stroke:#ffffff,stroke-width:2px,color:#ffffff
  linkStyle default stroke:#6e6e6e,stroke-width:3px
```

### J7 — Cost and provider dashboard

1. The dashboard shows spend per provider, per model, per use case (transcription, summarisation, mention detection, action decisions) and per content type.
2. Each figure shows a **predicted** cost (token estimates against current pricing, largely supplied by the LLM gateway layer) and, where the user has linked their provider billing, the **actual** metered cost — so the accuracy of the prediction is itself visible over time.
3. A "what if" comparison estimates what the same workload would have cost on other configured providers or models. All figures are ballpark and labelled as such: token usage is hard to predict precisely.
4. Costs are displayed in a configurable currency (GBP — pounds sterling — by default in the demo).

*Deferred from the MVP. The MVP does record the provider and model used for every call, which is the data this dashboard is built on later.*


## Further documentation

Sections 1–6 above are the product statement and user journeys — the primary review surface. Section 7 onwards describes the intended implementation and lives as separate pages in [`prd/`](docs/prd/), so this document stays focused:

| Section | Page | Covers |
|---|---|---|
| 7 | [Core concepts and domain model](docs/prd/07-core-concepts-and-domain-model.md) | Stages, providers, the offline knowledge store, trigger phrase, candidate pool, content types, pipelines |
| 8 | [Architecture](docs/prd/08-architecture.md) | System overview, backend and front end, the LLM's actual jobs |
| 9 | [Trust, safety and audit](docs/prd/09-trust-safety-and-audit.md) | The gate model, trust scores and calibration, audit, who can do what |
| 10 | [Extensibility](docs/prd/10-extensibility.md) | New providers, new provider types, vendor API versioning |
| 11 | [Deployment and portability](docs/prd/11-deployment-and-portability.md) | Local run, Terraform per cloud, v1 honesty |
| 12 | [Known limitations and honest tradeoffs](docs/prd/12-known-limitations.md) | Documented weaknesses and the stance taken on each |
| 13 | [Open source and business model](docs/prd/13-open-source-and-business-model.md) | Licence, patents, open core |
| 14 | [Landing page](docs/prd/14-landing-page.md) | The GitHub Pages product front door |
| 15 | [Decision log](docs/prd/15-decision-log.md) | How we got here, in order |
| 16–17 | [Open questions and next steps](docs/prd/16-17-open-questions-and-next-steps.md) | What's still unresolved, what happens next |
| — | [MCP specification](docs/mcp-spec.md) | The tools an AI assistant finds in CKA, and what an MCP server has to offer to be one of its providers |
| — | [MVP ticket breakdown](docs/prd/mvp-tickets.md) | The 23 tickets of the MVP, in order, with acceptance criteria — tracked as epic [#1](https://github.com/JamesTwisleton/capture-knowledge-action/issues/1). Delivery planning rather than a PRD section |
| — | [MVP demo script](docs/prd/demo-script.md) | The script for the demo recording, doubling as the MVP test plan (T21). Delivery material rather than a PRD section |
| — | [Changelog](docs/prd/changelog.md) | Version history of this document |

## License

Copyright 2026 James Twisleton.

Licensed under the **Apache License, Version 2.0** — see [`LICENSE`](LICENSE) for the full text. In plain terms: you may use, modify and redistribute this, including inside paid closed-source products, provided you keep the copyright notice and state what you changed. Apache 2.0 also carries a patent grant from every contributor, which protects people who adopt the project. [Section 13](docs/prd/13-open-source-and-business-model.md) explains the reasoning and what "open core" means here.

The `LICENSE` file is the canonical Apache 2.0 text, unmodified — `md5 3b83ef96387f14655fc854ddc3c6bd57`.
