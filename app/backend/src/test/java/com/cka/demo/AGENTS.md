# `com.cka.demo` — tests for seeding and reset

| Class | Covers |
|---|---|
| `DemoResetTest` | the checks, seeding, repair and carrying on after a failure, over real HTTP |
| `DemoWiringTest` | that demo mode is off as shipped, and that the paths and repository checked are those CKA is set up with |
| `DemoLiveTest` | a real repository; skipped unless its variables are set. **It uses up issue numbers for good** |

- **`FakeDemoGitHub` remembers what is written**, unlike T13's `FakeGitHub`, because the claims here
  are about the state a repository ends in. It numbers issues itself and never reuses a number.
- **Assert on `writes`, not only on the exception.** A refusal that comes after a write is the failure
  that matters most here.
