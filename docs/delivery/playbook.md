# Playbook: building CKA with agents

The aim is software one person can stand behind in an enterprise review, built mostly by agents.
Agents make writing code cheap. They do not make being *responsible* for it cheap, so the process
spends the person's time on the two things that stay expensive: deciding, and understanding.

## The loop

| Step | Who | Output |
|---|---|---|
| 1. Brief | Coordinator agent | [`briefs/TNN.md`](briefs/): the choices, options, a recommendation |
| 2. **Decide** | **Person** | Answers, recorded in the brief |
| 3. Build | Builder agent, own worktree and branch | Tests first, then code, small commits |
| 4. Attack | Fresh reviewer agents that did not write the code, three rounds ([`AGENTS.md`](../../AGENTS.md)) | Findings in the PR, including those rejected and why |
| 5. Prove | Builder, then CI | The evidence table below, the host, Linux and acceptance suites, and a real-service check where there is one |
| 6. Explain | Builder | [`walkthroughs/TNN.md`](walkthroughs/) |
| 7. **Merge** | **Person** | Reads the one-page brief, explains the PR's purpose and main risk, merges |

Steps 2 and 7 are the gates. Nothing passes them without a person.

## Ownership

**Nothing merges until the person merging it can explain why it exists, what could go wrong and
what proves it works.** They do not need to read every line. That makes them the slowest part of the
process on purpose.

- **Small PRs.** Each is readable in one sitting. A ticket that is not gets split, in reading order.
- **A one-page brief per PR.** It opens the walkthrough: purpose, risks, what the reviewers found, and
  which test proves each claim. The rest of the walkthrough is there for whoever wants the detail.
- **Answers in your own words.** The person states the purpose and the main risk in the PR, and the
  coordinator checks them against the code. A wrong answer means simplify the code or explain it
  again; it does not mean merge and move on.
- **The queue has a limit.** With two PRs waiting for review, builders stop.
  *Lifted until 25 December 2026 (James):* agents build ahead as far as they can without colliding,
  and PRs wait as drafts. The merge rule is not lifted, so the queue is worked through in order.
- **The brief beats the PRD.** Where a brief's **Decided** section and the PRD disagree, build the
  brief. The PRD is corrected in a PR of its own.
- **Decisions have an author.** A brief records who chose what and why, so "why is it like this?"
  never ends at "the agent did it".

## Evidence every PR carries

A table in the PR body, one row for each thing the PR claims to do:

| Claim | Test | Broken on purpose | Result |
|---|---|---|---|
| A meeting is published once | `FolderWatcherTest.name` | Removed the "already captured" check | Test failed, then passed when restored |

- **Every claim has a row.** That covers each acceptance criterion, each default in the brief, and
  each failure the PR says it handles. A claim with no test is deleted or marked **not proven**.
- **Every test has been seen failing** because the code was broken, not because the test was edited.
- **Reviewers check the table.** In each round, the reviewer breaks at least three claims of their own
  choosing, and looks for behaviour that no row mentions.
- **What a fake cannot prove is stated**, with the live check that would.

## What each part teaches

- **Briefs: specify outcomes, not steps.** An agent given a vague goal fills the gaps silently. A
  brief finds the gaps first. T08's found a hole in the PRD before any code existed.
- **Parallel work: split by files, not by size.** Two agents can work at once when neither edits
  what the other does. T08 (`provider/decision`, `pipeline`) and T13 (`provider/workitem`) qualify.
  T15 does not until both land, because it exposes what they produce. Two builders at a time is the
  normal limit here: the bottleneck is review, not typing.
- **Independent review: the author is the worst reviewer.** An agent that wrote the code shares its
  blind spots, so reviewers start with the diff and no history. The person reviews what is left:
  the rejected findings and the judgement calls. To build the skill, write down your own top three
  concerns before reading theirs, then compare.
- **Evidence: never accept "it works".** Ask what ran, where, and whether the test fails when the
  code is broken. A test that has never been seen failing has proved nothing yet.
- **Context: the repository is the memory.** Sessions end and forget. Whatever the next agent needs
  goes in an `AGENTS.md`, a brief or a test. If an agent repeats a mistake, fix the instructions,
  not only the code.
- **Evals: tests for judgement.** Ordinary tests cannot say whether mention detection is *good*.
  [`evals.md`](evals.md) is how that is measured, so a prompt or model change is compared with a
  number.

## Ready to merge

- [ ] CI is green, and the evidence table has a row for every claim.
- [ ] Three independent review rounds are recorded, including findings that were rejected and why.
- [ ] The person merging has stated its purpose and main risk in their own words.
- [ ] Known weaknesses are written down, with a ticket if they matter.
- [ ] You could explain to a security reviewer what it reads, writes, stores and sends out.

If the third box cannot be ticked, the change is not ready, however green it is. Ask the builder
to explain or simplify; "I can't follow this" is a legitimate review comment.

## Stacked branches

A ticket that needs unmerged work branches from that work's branch, and its PR targets that branch.
Merge from the bottom up; GitHub retargets the next PR when its base branch is deleted after merge.
