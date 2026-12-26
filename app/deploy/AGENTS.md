# `app/deploy`: CKA on somebody else's machines

`gcp/` is one Google Cloud machine running [the production stack](../docker-compose.production.yml). How a person
uses it: [`docs/google-cloud.md`](../../docs/google-cloud.md). AWS and Azure are not built.

| File | Runs | What |
|---|---|---|
| `main.tf`, `variables.tf`, `outputs.tf` | In Google's Infrastructure Manager | Makes the machine, network, empty secrets, bucket and alerts |
| `google.sh` | Sourced | Asks Google for a secret or a setting, as the machine |
| `boot.sh` | At every start, from the machine's metadata | Disk, Docker, then the version of CKA the settings name |
| `apply.sh` | After it, from that version | Keys, settings, containers, timers |
| `nightly.sh`, `units/` | Nightly, and hourly with `--report` | Backup to the bucket; how old the last one is |

- **`main.tf` must work with Terraform 1.5.7,** the newest that Infrastructure Manager runs for free.
- **No key or setting may go in Terraform.** Its state keeps every value in plain text.
- **Nothing here may print a key or a meeting's title.** A reason for not starting can quote a wrong setting. The machine's output is readable by everybody in the project.
- **A change to `boot.sh` or `google.sh` reaches a machine only when somebody deploys again** and restarts it.
  Everything else arrives with `CKA_VERSION`. So put new steps in `apply.sh`.
- **A new key** goes in `main.tf`'s list, under the name of its setting, and in the guide's table.
- `scripts/verify-gcp.sh` checks all of it without an account. `tests/machine` is its Debian and its stand-in for Google.
  It cannot check Google's own answers, a real certificate, or a real machine's start.
