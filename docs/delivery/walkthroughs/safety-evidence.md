# Safety evidence: walkthrough

[Safety evidence](../safety-evidence.md) · [threat model](../threat-model.md)

## The brief, on one page

**What you get.** A page that says what happens when somebody attacks CKA, with a test behind each row, and five small
holes closed.

**The main result.** If the models and an assistant believe everything a meeting says, CKA still closes nothing. It posts
at most one comment per ticket for each meeting, and quotes nobody unless you turn that on.

**The five holes.** None was serious.

| Hole | Now | Code from |
|---|---|---|
| "Close 1142" with a hidden character inside read as ticket 142 | It matches no ticket | T08 |
| A transcript could hold words that people cannot see and assistants can | Taken out as the document is read | T09 |
| So could a GitHub comment | Taken out as it is written | T13 |
| A title could show a ticket's number backwards | Taken out of every answer the page reads | T14 |
| Another website could show CKA inside its own page | Browsers refuse | T03 |

**What could go wrong**

1. **It is not proof that CKA is safe.** These are the attacks we thought of, and no real model was tried.
2. **Transcripts already captured keep their hidden characters.** Only new ones are cleaned.
3. **A meeting title made only to look different is still used as it is** in the vault and as CKA's key for the meeting.
4. **Text people type is not cleaned.** Only what CKA shows them is.

**For you to decide**

- Read "What an attacker could still do" on the page. Is any of it too much for the companies you have in mind?
  *Suggested: accept it for the MVP, and encrypt the disk.*

**Say it in your own words to merge:** the models are completely fooled. Why does no ticket close?

## Where to look

1. `FullyFooledTest`: the worst day, on the whole application.
2. `HiddenCharacters`: what is taken out, and why the joiners stay.
3. The last two sections of the [page](../safety-evidence.md), which are the honest part.
