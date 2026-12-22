# Build order

How the later tickets split into PRs. Line counts are estimates. T15, T16 and T24 carry their own split
in their briefs.

## T17, T19 and T23


Line counts are my estimates, excluding tests. Backend paths are under `app/backend/src/main/java/com/cka`.

**Shared first step: T15 PR 1, "store actions" (about 400 lines).** Best built straight after T08's gates PR. It should include:

- An action table: chain ID, ticket, type, exact comment text, status and last error, unique per chain, ticket and type.
- One service that applies an action, used by both accept and automatic comments.
- A ticket ID column on `audit_entry`, and a flag for decisions made through "accept all".
- A stable ID for each unmatched mention.

| PR | Contents | Files | Needs | Lines |
|---|---|---|---|---|
| T19-1 | Guard, seed, repair issues | New `demo/` package, seed file, small visibility changes in `provider/workitem`, `application.yaml`, `.env.example` | T13 | 500 |
| T23-1 | The arithmetic: decisions in, suggestions out | New files in `pipeline/` | Q1, Q2 | 200 |
| T23-2 | Link and dismiss | `core/AuditStep`, `pipeline/AuditTrail`, `provider/audit`, `api`, migration | T15-1, T13 | 400 |
| T23-3 | Suggestions endpoint, changing a line, PRD fix | `provider/decision/SqlThresholds`, `AuditTrail`, `AuditStep`, `api`, `README.md`, PRD 9.2, changelog | T23-1, T23-2, T08 | 350 |
| T17-1 | Failed state, retry, retry all, dismiss, restart recovery | `core/AuditStep`, `core/event/ActionFailed`, `AuditTrail`, action service, `api`, migration | T15-1, T13 | 500 |
| T17-2 | Failed scoring, switch provider | `pipeline/ActionStage`, `provider/decision`, `config`, `api` | T17-1; T08's question-answering PR; Jev for a live switch | 400 |
| T19-2 | Demo database and vault, local wipe, seeded history, endpoint | `demo/`, `config`, `docker-compose.yml`, `api` | T19-1, T15-1, T23-3 | 400 |
| Screens | Failed state; banners and resolve controls; reset button | `app/frontend` | T16 | 150 to 300 each |

T23's screens belong to T16. T17's and T19's are small PRs after it.

**Can start now, in parallel, once their questions are answered**

- **T19-1**, stacked on T13. Its only shared files are configuration and `provider/workitem`.
- **T23-1**, pure calculation in new files, tested without a database.
- **T22**, once T19's seed file is agreed, because the numbers are then known.

**Should wait**

- **T15-1** until T08's gates PR settles. Both edit `Action`, `AuditEntry`, `AuditTrail` and `ActionStage`.
- **T17-1 and T23-2** both need T15-1 and both edit `AuditStep` and `AuditTrail`. Run them one after the other, or stacked.
- Each migration takes the next free number when it merges. T08 has V5.

**Protect `cka-demo`'s numbering.** T13's opt-in live test needs an issue there, and creating one by hand uses up number 1. Seed first, or point that test at another repository.

**Checked and not checked.** GitHub's permissions page confirms that deleting a comment and editing an issue need Issues write, and that changing topics needs Administration write. T08's work was still changing while I read it, so recheck its names before building on them.

## T18, T20 and T25


Line counts are estimates of non-test lines.

| PR | Contents | Main files | Needs | Lines |
|---|---|---|---|---|
| T20-1 | Ports on `127.0.0.1` | `docker-compose.yml` | Nothing | 20 |
| T20-2 | Google consent in a container | `GoogleConsent.java`, `google-consent.sh`, `docker-compose.yml` | PR 41, T20-1 | 150 |
| T20-3 | `setup.sh`, `start.sh`, acceptance check | new scripts, `.env.example`, `verify-acceptance.sh`, `ci.yml` | T20-2, T13, T08's setting names, decision 1 | 400 |
| T20-4 | Setup guide | `docs/setup.md`, `README.md`, changelog | T20-3 | 250 |
| T18-1 | MCP endpoint, key, `Origin` check, and two tools over the existing unstored-meetings list and retry | `pom.xml`, `application.yaml`, `.env.example`, new `com.cka.mcp` | PR 41, T20-1 | 300 |
| T18-2 | The spec | `docs/mcp-spec.md`, links in README and `site/` | Provider part: T08 and T13 settled. Core part: T15 | 400 |
| T18-3 | Read tools | `com.cka.mcp` | T15, T18-1 | 300 |
| T18-4 | Acting tools, assistant test | `com.cka.mcp` | T17, T23, T18-3, decision 1 | 350 |
| T25-1 | Factories, current-provider lookup, stoppable capture; no visible change | `config`, `pipeline`, every provider package | T08, T13; before or with T24 | 600, split by provider if larger |
| T25-2 | Versioned configuration, `.env` import, store recorded per meeting | migration, `persistence`, `capture`, `RecaptureDeletedNotes` | T25-1, decision 2 | 500 |
| T25-3 | Propose, approve, check and switch, as service and REST | new `setup` package, `api` | T25-2, T26, decision 1 | 550 |
| T25-4 | Setup and approval page, web sign-in; removes `setup.sh`'s questions | `frontend/app`, `api`, `setup.sh` | T25-3, T16, T20 | 600, split sign-in out if larger |
| T25-5 | MCP tools, end-to-end assistant test | `com.cka.mcp`, spec | T25-3, T18; T24 for Confluence | 300 |

**Start now**
- **T20-1**, alone; it needs no decision.
- Then **T20-2** and **T18-1** in parallel, stacked on PR 41. They share no files. T18-1 does not depend on the open T18 decision.
- A draft of **T18-2's provider half** (docs only) can run beside them, but T08 may still change `DecisionProvider`.

The playbook says not to build while a brief's **Decided** section is pending, so starting T20-1, T20-2 or T18-1 first needs the owner's explicit yes.

**Wait**
- T20-3, for T13 to merge and T08 to name its Jev key and trigger-phrase settings.
- All of T25. T25-1 edits the packages T08 and T13 are changing. Doing it before T24 means the new providers are written once, in the new shape.

**Collisions**
- `.env.example` and `application.yaml`: T18-1, T20-3, T08, T13. T13's branch already adds a block to both.
- README version line and changelog: T18-2 and T20-4. Merge one at a time.
- Migration numbers: V5 is the next free one, and T08 will probably take it.

**For T15's builder:** put each operation in a service class, not the controller. T18 and T25 call the same methods, and today's `UnstoredCapturesController` calls its store directly.
