# `com.cka.demo` — tests for the demo's input, seeding and reset

| Class | Covers |
|---|---|
| `MeetingScriptTest` | the 40 issues in `src/main/resources/demo/issues.json`, and that [`meeting-script.md`](../../../../../../../../docs/prd/meeting-script.md) agrees with them |
| `DemoResetTest` | the checks on the repository, seeding, repair, refusing while busy, and GitHub before local data |
| `DemoDataTest` | every way the database or vault could be the wrong one, on real files |
| `DemoWiringTest` | the whole application: demo mode, starting, the endpoint and what the screens are given |
| `DemoLiveTest` | a real repository; skipped unless its variables are set. **It uses up issue numbers for good** |

**The input**

- **An issue's number is its position in the file**, because GitHub numbers issues as they are created.
  Never insert or reorder: the recorded meeting says these numbers aloud.
- **Never use the script as eval data.** It was written to provoke known outcomes.
- The backend container mounts only `app/backend`, so the script tests are skipped there. The host and
  CI run them.

**Seeding and reset**

- **`FakeDemoGitHub` remembers what is written**, unlike T13's `FakeGitHub`, because the claims here
  are about the state a repository ends in. It numbers issues itself and never reuses a number.
- **`DemoFolders` puts real data beside the demo's in every test.** Compare `realData()` before and after.
- **Assert on `writes`, or on the files, and not only on the exception.** A refusal that comes after the harm is
  the failure that matters most here.
