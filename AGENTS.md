# AGENTS.md

Instructions for AI agents working in this repository. Claude Code reads this file directly, as do other
agents following the [agents.md](https://agents.md) convention — no `CLAUDE.md` needed.

## Where the work is tracked

The board is a **GitHub Project**, not a repo-level project and not Trello:

- **CKA - Capture Knowledge Action** — <https://github.com/users/JamesTwisleton/projects/5>
- From the CLI: `gh project item-list 5 --owner JamesTwisleton --format json`. Status is a
  single-select field; move cards with `gh project item-edit --id <itemID> --field-id <fieldID>
  --project-id <projectID> --single-select-option-id <optionID>`, reading all four IDs from
  `gh project field-list 5 --owner JamesTwisleton --format json` and the `item-list` output rather
  than hardcoding them.
- Columns are `Backlog`, `Ready`, `In progress`, `In review`, `Done`. **`Ready` means pickable
  right now** — every dependency landed. A ticket whose `Depends on` line names unlanded work
  belongs in `Backlog`, however desirable it is. Dependencies are recorded per ticket in
  [`prd/mvp-tickets.md`](docs/prd/mvp-tickets.md), which is the canonical narrative; the issues are
  the working tracker.
- Issues are GitHub sub-issues of epic [#1](https://github.com/JamesTwisleton/capture-knowledge-action/issues/1).
  Ticket IDs (T01–T22) are stable identifiers and do **not** match issue numbers — T18 is issue #22,
  T22 is issue #25. Always map via the table in `prd/mvp-tickets.md`.
- When you move a card, comment on the issue saying why, citing the specific evidence (a merged PR,
  a file, a failing dependency). A status change with no reasoning is not reviewable.
- **Card moves need a local session; a Claude Code cloud session cannot do them.** `gh project`
  talks to GitHub's GraphQL API, which the cloud session proxy blocks, and the account-level REST
  paths for Projects v2 are blocked too because those sessions are scoped to this repository.
  Repo-scoped work — `gh pr create`, `gh issue comment`, `gh api repos/...` — is unaffected, so an
  agent in the cloud should open the PR and comment on the issue, then say plainly that the card
  still needs moving rather than reporting the ticket as fully tracked. Locally, `gh` needs the
  `project` scope: `gh auth refresh -s project`.
- **In a cloud session `gh auth status` reports the token as invalid. Ignore it.** `GH_TOKEN` there
  holds a placeholder the proxy swaps for real credentials, so the status output is wrong and the
  repo-scoped commands above work regardless. Don't spend time "fixing" it.

## How a ticket gets built

[`docs/delivery/playbook.md`](docs/delivery/playbook.md) is the loop. A ticket starts from a brief
whose choices a person has answered, and its PR adds a walkthrough. Do not start building while a
brief's **Decided** section is pending, and never merge: that is the person's gate.

## Formatting — run this once per clone

```sh
git config core.hooksPath .githooks
```

Java is formatted by [Spotless](https://github.com/diffplug/spotless) using Palantir's style
(four-space indents, 120 columns), and `.githooks/pre-commit` applies it to staged Java before a
commit is written. Hooks are not cloned with a repository, so that one command is the install
step; without it nothing breaks locally, but CI will reject the formatting.

- **CI is the guarantee, the hook is the convenience.** The `Java formatting (Spotless)` job runs
  `mvn spotless:check` on every PR and is a required check on `main`, so `--no-verify` or a
  missing hook is caught before a PR can merge.
- **Fix a failure with `./mvnw spotless:apply`** in `app/backend`. Never hand-reformat to satisfy
  it, and never add `// @formatter:off`.
- **Only Java is formatted.** The plugin declares a `<java>` section and nothing else, so the
  front end is untouched — it has no formatter of its own yet.
- The hook refuses to reformat a **partially staged** file rather than sweeping unstaged edits
  into the commit. Stage the rest, or run `spotless:apply` yourself.

## Engineering conventions — read this before writing code

**Check what already exists before building it.** Tickets are written in advance and go stale.
Read the code first: the thing your ticket describes may already be there, half there, or there
under a different name. Say so and adjust scope rather than building it twice. The same applies
in reverse — if you find something a later ticket needs and it costs nothing now, leave it.

**Prefer the platform to your own code.** Spring Actuator already serves health; Next already
watches files; Compose already sequences startup. A hand-written version of something the
framework ships is code to maintain, plus a divergence waiting to happen. (This is the standing
"Ponytail" rule: does it need to exist, is it already here, does the platform do it.)

**Every acceptance criterion gets a test that runs in CI.** Not a note saying it was checked by
hand — a test. Assert behaviour, not configuration: an open port is not a debugger, and a running
container is not a service that answers.

**A test, though — not necessarily a shell script.** `app/scripts/verify-acceptance.sh` brings the
environment up and runs every file in `app/scripts/tests/` against it on every PR, but that
layer earns its place only where no JUnit test can reach: the *composed* stack. That a volume
mount puts the database on the host, that a port answers, that the image we built actually starts
— those need a running environment. Everything else belongs in `app/backend/src/test`, where it
runs in seconds, fails with a stack trace instead of a grep that found nothing, and gets
refactored along with the code it checks.

So the bar for a new file in `app/scripts/tests/` is one sentence in its header saying what it
proves that the JUnit tests cannot. If that sentence is hard to write, or comes out as "the same
thing, but against the real database", the check does not need to exist — and a check that can
only assert weakly (grepping a binary file, matching a substring that might appear elsewhere) is
worth less than the JUnit test it duplicates. A ticket landing is not by itself a reason for a
script; the suite is at 14 files and ~1000 lines of bash, and that is the direction of travel to
argue against, one ticket at a time. This is the "Ponytail" rule above, applied to our own
test layer.

- **Adding a check is three edits, not one.** The new file under `app/scripts/tests/`, a line
  registering it in the right phase of `verify-acceptance.sh`, and the upper bound of the
  `acceptance` job's name in `ci.yml` — `Acceptance criteria (T01–T10, T14, T20, T26)`, which covers
  every criterion the suite reaches; T11 is absent deliberately, see above. That name is the only
  place a reader sees how far the suite reaches, so it goes stale the moment a ticket adds a check
  and leaves it alone. Bump it in the same commit as the test, and say so in the PR.
- **Rename that job freely, but never the Spotless one.** The single required status check on
  `main` is `Java formatting (Spotless)`, matched by its exact name: renaming it would leave the
  requirement waiting on a context that never reports again, and block every PR. The acceptance
  job is not a required check, which is what makes bumping its range safe. Verify with
  `gh api repos/:owner/:repo/branches/main/protection --jq '.required_status_checks.contexts'`
  before renaming any job.

**The repository has four places, and things belong in exactly one.** `app/` is everything
runnable — backend, frontend, compose file, scripts, entry points; work from there, not the root.
`docs/` is all documentation, the PRD included. `site/` is the published GitHub Pages site,
deployed by a workflow. The root holds only `README.md`, `AGENTS.md` and `LICENSE`, and should
stay that way. Link to `README.md` rather than restating it.

**Secrets live in `app/data/secrets/`, one file each, named after the Spring property it sets.** Git ignores
`app/data/`, and `app/.env`, which holds the other settings and, on an older installation, keys too.
Never track either or paste their contents into a commit, a comment or an issue.

## Before you raise a PR, review it adversarially — three times

Once the work is green and before `gh pr create`, run a pass over the whole diff as a hostile
reviewer who holds the conventions above and wants the change to be **smaller**. Not a summary of
what you built — a hunt for what should not survive. Act on what it finds, re-run everything, and
then **do it twice more**. Three rounds, each over the diff as it now stands. Findings from all
three go in the PR, including the ones you decided not to act on and why.

**Why three and not one.** The first round finds what you already half-knew was weak, and fixing
it changes the diff — so the second round is reading different code, including the code the first
round wrote, which nobody has reviewed at all. In practice the rounds find different classes of
thing: the first catches the obvious passengers, the second catches what the fixes introduced and
the claims the fixes made, and the third is where the quiet ones turn up, because by then the
loud ones are gone and there is nothing else to look at. A round that finds nothing is a finding
in itself — record it and stop early only on the third.

**Each round is a fresh read, not a re-check of the last one's list.** Re-reading your own
findings is how a pass turns into a summary. Start from the diff again.

- **Brevity is the goal.** Every field, method, test, comment, column and config key earns its
  place or goes. The usual catches: a field nothing populates, a method with one caller that
  duplicates what the caller already has, a second check asserting what another check already
  proves, a comment restating the line below it, an index column that changes no query plan.
- **Verify the claims, do not re-read them.** A comment saying an index serves a sort gets an
  `EXPLAIN QUERY PLAN`; one saying a check catches something gets that something broken on
  purpose to watch it fail. A justification nobody tested is a guess in a confident voice.
- **Check the standing traps.** An applied migration is immutable, comments included. A new
  folder holding source needs an `AGENTS.md`. A new acceptance check is three edits. An ordering
  guarantee needs a column, not a hope. A `@NonNull` field added to a core record breaks every
  fixture that builds one — find them all, including the ones in unrelated tests.
- **Re-run everything afterwards**, because an adversarial pass that changes nothing was not a
  review, and one that changes something invalidates the green run that preceded it.

## CI runs on Linux. Your laptop is not the target

Every job in `ci.yml` runs on `ubuntu-latest`, and the stack runs in Linux containers. A Mac
agrees with that most of the time and then quietly does not, so a green local suite is evidence,
not proof. Three layers, cheapest first:

1. **The host suite** — `./mvnw test` from `app/backend`. Fast, and the only place the
   Testcontainers tests can run, because a container cannot reach the host's Docker socket.
2. **The same suite on Linux** — `docker compose exec backend mvn test -Dtest='!RabbitEventBusTest,!DurableSubscriptionTest,!PipelineRestartTest,!SetupGuideTest,!LoadTest'`.
   Catches what the platform decides rather than what the code says: a case-sensitive filesystem
   (APFS is case-*insensitive* by default, so two notes differing only in case are one file on a
   Mac and two on Linux), the default charset and locale, and absolute paths like `/data` that
   exist in the container and nowhere else. Drop `-o` the first time — the image's local
   repository is not the host's and will need to fetch the surefire provider.
3. **The composed stack** — `./app/scripts/verify-acceptance.sh`. The only layer that crosses the
   container/host boundary, and the only one that can see what lives there.

**The layer that matters is the one you will be tempted to skip.** Anything crossing that
boundary — a mounted volume, a file another account has to open, a path that means something
different inside and out — is invisible to layers 1 and 2 *by construction*, because there the
process that writes the file is the process that reads it. T06 shipped notes at mode `0600`,
which every unit test on the host happily read because it owned them, and which CI could not
read at all: `grep: Permission denied`. Docker Desktop maps uids on bind mounts, so no amount of
local running would have shown it. **A provider that writes somewhere a person later opens needs
an acceptance check, and CI is where that check first tells the truth.**

Also assume `x86_64` in CI against `aarch64` on an Apple machine. It rarely matters for the JVM;
it matters for any image tag, native library or checksum.

## PRD versioning — read this before editing README.md or anything under prd/

The PRD is `README.md` (Sections 1–6) plus the **numbered section pages** under [`docs/prd/`](docs/prd/) (Section 7 onward).
It carries a version line at the top of `README.md` — `**Product Requirements Document — Draft vX.Y(.Z) for
review**` — and a matching top entry in [`prd/changelog.md`](docs/prd/changelog.md).

**Not everything under `prd/` is the PRD.** Two delivery documents live there because they belong with the
documentation, but they are not numbered sections and **editing them does not require a version bump**:

- [`prd/mvp-tickets.md`](docs/prd/mvp-tickets.md) — the MVP ticket breakdown, tracked as GitHub epic #1.
- [`prd/demo-script.md`](docs/prd/demo-script.md) — the demo script, doubling as the MVP test plan (T21).

Each carries a note at the top saying so. If a change to one of them *also* changes a numbered section — say a
new ticket introduces a concept Section 7 has to define — then the edit to the numbered section is what earns
the bump, not the edit to the ticket file.

**Rule: never bump the version to v1.0 unless the user has explicitly said the draft is verified/approved.**
`README.md`'s own "Status" line says feedback is still being sought (see `prd/changelog.md` v0.8) — the version
number must not contradict that by claiming a finished, approved 1.0.

- From **v0.9 onward**, incremental edits bump the **third** number, not the second: v0.9 → v0.9.1 → v0.9.2 → …
  (standard semver patch bumps). Do not go v0.9 → v1.0, and do not go v0.9.4 → v1.0 either — v1.0 is never the
  automatic next step after any v0.9.x.
- Only move to v1.0 when the user explicitly says so (e.g. "the draft is verified," "ship v1.0," "graduate
  the version") — treat this as a deliberate, user-initiated milestone, never something you infer or default to.
- v0.1 through v0.9 predate this rule and were not retroactively renamed. The three-part scheme starts at v0.9.1.
- If you are ever unsure whether an edit "counts" as verification (it almost never does — a content fix,
  a rebuild, a new feature, a correction is not the same as human sign-off), treat it as not verified and
  keep bumping the patch number.

**When you make a content edit to the PRD that warrants a version bump** (the established pattern: most
substantive edits to `README.md` or any numbered section page under `prd/` get one, but see the two exceptions
above — see the changelog history for examples),
update both of these together:

1. The version line at the top of `README.md`.
2. A new top entry in `prd/changelog.md` describing what changed and why.

This rule exists because a version number is a claim other people will trust at face value — an LLM agent
skimming just the version line, or a stakeholder glancing at the repo, should never be misled into thinking
this PRD has cleared review when it hasn't.
