# `rehearsal/` — the demo script, performed in CI

[Beyond scope](../../../docs/delivery/walkthroughs/demo-rehearsal.md): deleting this folder and
`.github/workflows/rehearsal.yml` removes all of it but this folder's line in `../AGENTS.md`.

| | |
|---|---|
| `run.sh` | Makes keys, a certificate and an `.env`, starts the whole stack in demo mode, and runs the beats. CI only |
| `stand-ins.mjs` | Google Drive, GitHub, Anthropic and TypeSafe, and pages that show the first two |
| `docker-compose.yml` | Gives those services' names to the stand-ins, and makes CKA trust only their certificate |
| `rehearsal.spec.ts` | One test for each beat of the [demo script](../../../docs/prd/demo-script.md), with its pictures |

- **CKA runs as it ships.** Nothing in the product knows about the rehearsal. Keep it so: a setting only for this
  would mean rehearsing something else.
- **The summary is written in advance, and the scores are a table** chosen to give the outcomes in the [meeting script](../../../docs/prd/meeting-script.md). So
  this proves the parts work together, and never that a real model would agree.
- **The reset has no button yet,** so beat 11 sends the request behind it. When there is one, press it there.
- **It is not the demo recording.** That is T21, and James's.
