# Safety evidence: walkthrough

[Safety evidence](../safety-evidence.md) · [threat model](../threat-model.md)

## The brief, on one page

**What you get.** A page that says what happens when somebody attacks CKA, with a test behind each row, and five small
holes closed.

**The holes.** None was serious.

| Hole | Now | Code from |
|---|---|---|
| "Close 1142" with a hidden character inside read as ticket 142 | It is read as 1142, as people see it | T08 |
| A transcript or meeting title could hold words that people cannot see and assistants can | Taken out as the folder is read | T09 |
| So could a ticket, and a GitHub comment CKA writes | Taken out both ways | T13 |
| A title could show a ticket's number backwards, and a note could still do it to a link | Taken out before the page shows them | T14 |
| Another website could show CKA inside its own page | Browsers refuse | T03 |

**What could go wrong**

1. **It is not proof that CKA is safe.** These are the attacks we thought of, and no real model was tried.
2. **Transcripts already captured keep their hidden characters.** Only new ones are cleaned.
3. **A meeting already captured whose title holds such a character is captured once more,** under the clean title. If it was stuck,
   its old entry on the page cannot be retried. Its tickets can get a second comment, since CKA goes by the title. Such titles
   are rare.
4. **Two recordings whose names differ only by a hidden character are one meeting,** and the second is not captured.
5. **The flags of England, Scotland and Wales become a black flag.** They are spelled with hidden letters.

**For you to decide**

- Read "What an attacker could still do" on the page. Is any of it too much for the companies you have in mind?
  *Suggested: accept it for the MVP, and encrypt the disk.*

**Say it in your own words to merge:** the models are completely fooled. Why does no ticket close?

## Where to look

1. `FullyFooledTest`: the worst day, on the whole application.
2. `HiddenCharacters`: what is taken out, and why the joiners stay.
