# Delivery (`docs/delivery/`)

How CKA gets built, as opposed to what it is (the PRD) or what the tickets are
([`mvp-tickets.md`](../prd/mvp-tickets.md)). None of this is a numbered PRD section, so editing it
needs no version bump.

- [`playbook.md`](playbook.md) — the loop every ticket goes through, and who decides what.
- [`roadmap.md`](roadmap.md) — what CKA is for against what already exists, the order of work, and
  the tickets that come after the MVP.
- [`evals.md`](evals.md) — how the decision layer's accuracy and safety are measured.
- [`decisions.md`](decisions.md) — what is waiting for the owner to decide, on one page.
- [`threat-model.md`](threat-model.md) — what CKA holds and sends, how it could be attacked, and
  which ticket closes each gap.
- [`safety-evidence.md`](safety-evidence.md) — each attack tried on CKA, the test that makes it, and what an attacker could
  still do.
- [`build-order.md`](build-order.md) — how the later tickets split into PRs, and what can run together.
- `briefs/TNN.md` — written **before** a ticket is built. The choices a person has to make.
- `walkthroughs/TNN.md` — written **after**. Opens with a one-page brief for the person merging. How the code works, the evidence, and questions to
  check the reader can explain it.

## Writing here

- **A brief is one page.** Only choices that are expensive to reverse or visible to users go to a
  person; the rest are listed as defaults the agent will take. Record the answer in the brief, with
  the date, so it is the decision's home.
- **A walkthrough explains, it does not advertise.** Reading order, the one or two ideas that
  matter, what breaks if they are removed, what is still weak. Link to code rather than copying it.
- **Cite code by class and method, not line number.** Line numbers were wrong within a day.
- **Evidence is something that ran.** Name the command or the CI run and its result. "Not run" is a
  valid entry; an unstated gap is not.
- This repository is public. No credentials, no real meeting content, nothing about people.
