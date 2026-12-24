# `com.cka.demo` — seeding and resetting the demo

Puts the demo back to its starting state (T19): its GitHub issues, then its own database and vault. It
exists only with `CKA_DEMO_MODE=true`.

| Class | Does |
|---|---|
| `DemoReset` | What `POST /api/demo/reset` calls: refuse, or do GitHub first and local data after |
| `DemoRepository` | Every check on the repository, and every write to GitHub |
| `DemoData` | Every check on the database and vault, and the only code that deletes local data |
| `DemoHistory` | The invented decisions in [`demo/history.json`](../../../../resources/demo/history.json), written the way real ones are |
| `DemoStart` | Stops CKA starting in demo mode with paths that are not the demo's, or out of it with the demo's data |
| `SeedIssue` | One issue in [`demo/issues.json`](../../../../resources/demo/issues.json), and its hidden marker |

- **A write goes in `DemoRepository` and a deletion in `DemoData`, nowhere else.** Their constructors are private
  and `afterEveryCheck` is the only way to get one, so nothing happens before the checks pass.
- **Ask `PipelineProviders` once for each reset.** Providers can change while CKA runs, and the one checked
  has to be the one written to. The repository is read from the provider itself, never from the settings.
- **A new check needs a row in `repositoriesThatFailOneCheck` or in `DemoDataTest.mistakes`**, which prove that
  nothing was changed.
- **Trust no setting about local data.** SQLite says which file is open, and links are followed first.
- **A path is not enough either**, because Docker can mount the wrong folder at the right path. So data that
  does not carry the demo's mark is refused, unless it is empty. The marks are SQLite's `application_id` and a
  file in the vault. Changing either locks out a demo that is already set up.
- **The reset keeps the versions of the settings (T25).** They are the installation's, and the database refuses to
  delete one.
- **A migration that adds rows** needs the same rows left by `DemoData.wipe`. `leavesANewDatabase` fails until it does.
- **Never insert, remove or reorder the seed issues.** GitHub numbers them in the order they are
  created and never reuses a number, and the recorded meeting says the numbers aloud.
- **Changing the marker locks out a repository that is already seeded.** Its issues would no longer
  look like CKA's.
- **The repository's name must be `cka-demo`, or `cka-demo-` and more.** No other check protects a repository that holds
  code and no issues.
- **`IllegalStateException` needs a person: a refusal, a wrong number, or a change GitHub did not make.**
  After a `GitHubException`, pressing again carries on, once any problem with the token is fixed.
