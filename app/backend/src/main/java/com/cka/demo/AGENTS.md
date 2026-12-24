# `com.cka.demo` — seeding and resetting the demo

Puts the demo's GitHub issues back to their starting state (T19). It exists only with
`CKA_DEMO_MODE=true`. The demo database, the button and its endpoint are not built yet.

| Class | Does |
|---|---|
| `DemoReset` | What the button will call: check, restore each issue, delete CKA's comments |
| `DemoRepository` | Every check, and every write to GitHub |
| `SeedIssue` | One issue in [`demo/issues.json`](../../../../resources/demo/issues.json), and its hidden marker |

- **A write goes in `DemoRepository`, nowhere else.** Its constructor is private and
  `afterEveryCheck` is the only way to get one, so nothing can be written before the checks pass.
- **Ask `PipelineProviders` once for each reset.** Providers can change while CKA runs, and the one checked
  has to be the one written to. The repository is read from the provider itself, never from the settings.
- **A new check needs a row in `repositoriesThatFailOneCheck`**, which proves nothing was written.
- **Never insert, remove or reorder the seed issues.** GitHub numbers them in the order they are
  created and never reuses a number, and the recorded meeting says the numbers aloud.
- **Changing the marker locks out a repository that is already seeded.** Its issues would no longer
  look like CKA's.
- **The repository's name must be `cka-demo`, or `cka-demo-` and more.** No other check protects a repository that holds
  code and no issues.
- **The database and vault must be directly inside one `data/demo` directory.** Whatever sets the
  demo's paths has to keep to that: `data/demo/cka.db` and `data/demo/vault`, for example.
- **`IllegalStateException` needs a person: a refusal, a wrong number, or a change GitHub did not make.**
  After a `GitHubException`, pressing again carries on, once any problem with the token is fixed.
