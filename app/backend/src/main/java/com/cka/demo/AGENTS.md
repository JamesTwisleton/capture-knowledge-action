# `com.cka.demo` — the demo's input

The synthetic issues (`src/main/resources/demo/issues.json`, read by `SeedIssue`) and
`MeetingScript`, which puts their real numbers into
[`meeting-script.md`](../../../../../../../../docs/prd/meeting-script.md). T19's seed and reset
belong here too. Nothing in the pipeline may depend on this package.

- **Order matters in `issues.json`.** GitHub numbers issues as they are created, and any issue whose
  number is read aloud needs one of at least 10. Create them in file order; add quiet ones at the top.
- **Never recreate an issue after the meeting is recorded.** GitHub does not reuse numbers, so the
  recording would name dead tickets. A reset has to restore the same issues.
- **Never use this as eval data.** The script was written to provoke known outcomes, so scoring well
  on it proves nothing.
