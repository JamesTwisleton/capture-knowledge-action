# `com.cka.demo` — tests for the demo's input

`MeetingScriptTest` checks the 40 synthetic issues in `src/main/resources/demo/issues.json` and that
[`meeting-script.md`](../../../../../../../../docs/prd/meeting-script.md) agrees with them. T19's seed
and reset will load the same file.

- **An issue's number is its position in the file**, because GitHub numbers issues as they are created.
  Never insert or reorder: the recorded meeting says these numbers aloud.
- **Never use the script as eval data.** It was written to provoke known outcomes.
- The backend container mounts only `app/backend`, so the script tests are skipped there. The host and
  CI run them.
