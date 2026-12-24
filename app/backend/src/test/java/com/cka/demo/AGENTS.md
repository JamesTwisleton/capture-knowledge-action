# `com.cka.demo` — tests for seeding and reset

| Class | Covers |
|---|---|
| `DemoResetTest` | the checks on the repository, seeding, repair, refusing while busy, and GitHub before local data |
| `DemoDataTest` | every way the database or vault could be the wrong one, on real files |
| `DemoWiringTest` | the whole application: demo mode, starting, the endpoint and what the screens are given |
| `DemoLiveTest` | a real repository; skipped unless its variables are set. **It uses up issue numbers for good** |

- **`FakeDemoGitHub` remembers what is written**, unlike T13's `FakeGitHub`, because the claims here
  are about the state a repository ends in. It numbers issues itself and never reuses a number.
- **`DemoFolders` puts real data beside the demo's in every test.** Compare `realData()` before and after.
- **Assert on `writes`, or on the files, and not only on the exception.** A refusal that comes after the harm is
  the failure that matters most here.
