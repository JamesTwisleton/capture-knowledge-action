# `com.cka.demo` — tests for the demo's input

`MeetingScriptTest` also checks the committed `docs/prd/meeting-script.md`. The backend container
mounts only `app/backend`, so that one test is skipped there; the host and CI run it.
