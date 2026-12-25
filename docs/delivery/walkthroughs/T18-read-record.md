# T18 walkthrough: a record of what assistants read

**Beyond scope.** No ticket asks for this and none depends on it. Closing it unmerged means that an assistant can read
every transcript and nobody could ever tell which ones it had read.

## The brief, on one page

**Why it exists.** Whoever has CKA's assistant key can read whole transcripts, and what they read goes to the company that
runs the assistant. CKA recorded what an assistant did, but not what it read.

**What changes for you.** A meeting's history now has a line such as "Read by assistant. Read with read_meeting_note. Read by an
assistant for local", with the time. "local" is the name of the key. It never holds the words read or searched for.

| The assistant asks for | Recorded in the history of |
|---|---|
| A note, a history or one item | That meeting |
| A list or a search | Each meeting the answer names, once |
| CKA's status | None: it says nothing about a meeting |
| To approve, retry or dismiss something | That meeting, even if it is refused or already settled. What it did is a line of its own, as before |

**If a read cannot be recorded, it is refused, and nothing is done.** A full disk, a locked database or no audit log at all means
that the assistant is told nothing about any meeting that has a number. The other way round, a transcript could leave with no trace exactly when something is wrong. People's own
pages do not depend on this.

**What could go wrong**

1. **It says which key, not which person.** Everybody shares one key. The production profile still refuses to start with it.
2. **It says what CKA sent, not what became of it.** If the connection breaks, the line is there and the assistant may have nothing.
3. **An assistant that asks often fills the history.** Each question adds a line to each meeting it names. An assistant does not
   see these lines, so its own answers do not grow.
4. **Two things leave no line:** titles of meetings captured before CKA kept a list of them, because it has no number to
   record them under; and people reading on CKA's own page.
5. **Whoever can write to the database file can remove a line,** as with the rest of the audit log.

**What proves it**

| Claim | Proof |
|---|---|
| Every tool leaves one line on each meeting it tells of | Every one is called and the whole line compared. Two are refused, and leave a line too. A new tool fails the test until it is added |
| Nothing said or searched for is in it | The same comparison: the line holds the tool's name and nothing else |
| No record, no answer | The database is made to refuse the line: no tool sends anything about a meeting, or changes anything |
| No other pipeline's meeting is touched | The other pipeline's history gains nothing |
| It is not counted as a decision | The trust score and calibration read other steps, and the page says "Read by" |

**For you to decide**

- Should lists and searches be recorded, or only notes, histories and items? They give titles, and unmatched mentions give
  passages. *Suggested: all, as built. If histories fill up, drop the lists that give only titles.*
- Should reads by signed-in people be recorded too? *Suggested: not now. They are named people you gave access to.*

**Say it in your own words to merge:** why does CKA refuse to answer, rather than answer and log an error?

## Where to look

1. `read(...)` in `AssistantTools`: ask, record, then answer.
2. `AuditTrail.readByAssistant`: the words of the line.
3. `readsAreRecorded` and `noRecordNoAnswer` in `WhatAssistantsReceiveTest`.
