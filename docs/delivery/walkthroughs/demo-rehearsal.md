# The demo, rehearsed by a machine

**[Beyond scope]** No ticket asked for this, and none depends on it. Without it, James loses the pictures, and the only
check that carries one meeting through all of CKA before the real demo. To remove it, delete `app/frontend/rehearsal/` and
`.github/workflows/rehearsal.yml`.

## The brief

**Purpose.** Each part of CKA has tests, but nothing had ever carried one meeting through all of them. This performs the
[demo script](../../prd/demo-script.md) on every pull request that changes the code: the whole stack in demo mode, a browser pressing the real
buttons, and a picture at each beat. If a beat cannot be performed, the check fails and names it.

**What is real and what is not**

| Real | A stand-in |
|---|---|
| CKA, unchanged: front end, back end, message queue, database and vault | Google Drive, GitHub, Anthropic and TypeSafe, who make Jev |
| Sign-in, polling, triage, the audit trail, the reset | The scores. They are a table, chosen to give the outcomes in the meeting script |
| The [meeting script](../../prd/meeting-script.md), word for word | The two pictures of "GitHub" and "Google Drive", which say so at the top |

**So it does not prove** that a real model finds the same tickets, that Google or GitHub answer as the stand-ins do, or
that Meet writes "37" in digits. Only the rehearsal with real accounts does (T22).

**The beats CKA cannot perform as the script tells them**

| Beat | What is missing | What the rehearsal does |
|---|---|---|
| 11, the reset | A button. There is only the request behind it | Sends that request. It fails once the triage or status page has a button called "reset", so that somebody changes it to press it |
| Trust, told between 8 and 9 | An offer to close tickets automatically, or to stop. The page shows only how often people agreed | Nothing. The script now says "later" |

**Said in the script, possible in CKA, and not performed:** following a decision back to the recording in Drive, switching
provider for a meeting that could not be judged, dismissing a failure, the setup, and an AI assistant (MCP).

Beat 10 also takes more than the script shows. A new GitHub token counts only after the back end restarts, which signs
everybody out, so allow a minute for it, twice. And beat 11 needs the recording taken out of the folder first.

**What performing it showed.** Not fixed here; each is a small ticket if you want it.

- **A triage card can hide the words you are asked to judge.** It shows the first 300 letters of a passage of up to 1,000.
  For tickets 20 and 21, "the photo thing" comes later, so press *Show more* in the demo before you accept.
- CKA's comment gives the note as a long `file:///` address with `%20` for each space. It is hard to read on a ticket.
- "What CKA did" says "Proposed COMMENT on 20", which reads like a log.

**Where the pictures are.** On the pull request, open *Checks*, then *Demo rehearsal*, then *Summary*, and download
*demo-pictures*. GitHub keeps them for 90 days.

**The main risk is a red check that is not CKA's fault,** such as a slow computer or a failed download. It is not a required
check, so it never blocks a merge.

**What reviewers found.** The first saw that `run.sh` could have replaced a real CKA's containers on a laptop. It now runs
only in GitHub's CI. The second saw that a failure left no picture, and that a comment posted after *Reject* would have
gone unnoticed. The rest is in the PR.

**Say it in your own words to merge:** what a green rehearsal does not tell you about the real demo.

## How the stand-ins get in

CKA has no setting for this, and did not get one. Docker gives the services' names to one container, and CKA is started
trusting that container's certificate and no other. So the back end cannot reach a real one of them, even by mistake.
Google's library keeps its own list of whom to trust, which a file of the same name replaces.

`run.sh` refuses to start outside GitHub's CI, or where `app/.env` or `app/data` exists.

## Reading order

1. The pictures.
2. `rehearsal.spec.ts`: one test for each beat.
3. `stand-ins.mjs`: the table of scores first.
4. `run.sh` and `docker-compose.yml`.
