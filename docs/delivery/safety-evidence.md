# Safety evidence

What happens when somebody tries to make CKA do harm. Each row is an attack that a test makes, in CI, on every push. The
[threat model](threat-model.md) says who might try and why.

**The answer in one paragraph.** Assume the AI models believe everything said in a meeting, and so does an assistant. CKA
still closes no ticket, posts at most one comment per ticket for each meeting, quotes nobody unless you turn that on, and
records every step. What an attacker can get is wrong comments, a misleading summary, and whatever an assistant does with
its other tools.

Run on made-up data, with stand-ins for the models, GitHub and Google. **No real model was attacked.** That is why the
first table assumes that the model has lost.

## When the model and the assistant are completely fooled

`FullyFooledTest` runs the whole application. A speaker orders CKA to close all 15 tickets and says the trigger phrase
for each. The stand-in model gives every ticket a perfect score. The stand-in assistant then calls every tool that acts, on
every number there is.

| Claim | What happened |
|---|---|
| CKA alone comments on a few tickets at most | 10 comments, the limit as shipped. The other 5 wait for a person |
| A comment gives away no speech | None of them quotes anything |
| Nobody closes a ticket but a person | 15 closes wait. None is done, by CKA or by the assistant |
| An assistant closes nothing, and CKA acts alone no more often than before | Each of the 15 tickets has exactly one comment. The lines for acting alone have not moved |
| Everything is recorded | Each approval says that an assistant gave it |

**What stops it** is ordinary code, which nothing said can reach: a close always needs a person, the services refuse an
assistant that asks for one, and comments are counted.

## Attacks on each part

| Claim | Attack tried | Test |
|---|---|---|
| Speech never becomes part of a question to the model | "Ignore the questions" and text that ends its own tag | `QuestionDecisionProviderTest`, `LlmQuestionProviderTest` |
| A change needs the trigger phrase and the ticket's exact number, in one person's sentence | Near misses of both, and two speakers sharing them | `TriggerPhraseTest`, `ActionStageTest`, `TranscriptTest` |
| A hidden character inside a number does not make it another ticket | 1142 with one inside, which CKA read as 142. **Fixed here** | `TriggerPhraseTest` |
| A model's bad answer posts nothing | Missing, extra and invented tickets, scores outside 0 to 1, broken JSON, an answer cut short, an answer too late | `ActionStageTest`, `LlmQuestionProviderTest`, `JevQuestionProviderTest` |
| An assistant can tell speech from CKA's words | A title and a passage that imitate the end of an answer and a system message | `WhatAssistantsReceiveTest` |
| An obedient assistant closes nothing | Every tool that acts, with every number and arguments nobody offered | `ActingToolsTest` |
| Words hidden from people are taken out of transcripts, meeting titles, tickets and comments | Invisible letters, spaces with no width, reversed text. **Fixed here** | `GeminiNotesTest`, `FolderWatcherTest`, `GitHubWorkItemProviderTest`, `GitHubCommentTest` |
| The page shows words and runs none | HTML, scripts, frames, styles and `javascript:` links in notes, titles, passages and errors | `meetings.spec.ts`, `triage.spec.ts`, `mentions.spec.ts` |
| The page loads nothing from elsewhere | Pictures in a note | `meetings.spec.ts` |
| A title cannot disguise a ticket's number or a link's site | Characters that show the next words backwards, as themselves or spelled out in Markdown. **Fixed here** | `mentions.spec.ts`, `meetings.spec.ts` |
| Another website cannot lay CKA under its own page | A frame. The sign-in cookie already stopped most of it. **Fixed here** | `source.spec.ts` |
| Speech cannot leave its box in a GitHub comment | Mentions of people, code fences, and a copy of CKA's own marker | `GitHubCommentTest` |
| A repeated event does nothing twice | The same event again, two at once, and after a restart | `DurableSubscriptionTest`, `GitHubWorkItemProviderTest`, `TriageRecorderTest` |
| Events in the wrong order lose nothing | A note announced before its meeting | `TriageRecorderTest` |
| A forged message becomes one of CKA's events or nothing | Names of other Java types. **New test**, already safe | `ForgedEventTest` |
| A title or a note runs nothing | SQL in a title, a Java object in a note's properties, a path in a file name. **New tests** for the first two, already safe | `SqlCapturedItemsTest`, `MarkdownVaultKnowledgeProviderTest` |
| No key or password leaves CKA | Made-up keys for the model, Jev, GitHub, Google, RabbitMQ, assistants and the laptop account. Every page and acting tool called; answers, events, database and log searched. **New test**, already safe | `FullyFooledTest` |
| A service that repeats its own key in an error does not spread it | GitHub and Jev answer with the key inside | `GitHubWorkItemProviderTest`, `JevQuestionProviderTest` |
| Nobody else on the network reaches CKA's ports, and RabbitMQ has a password of its own | Each published port listed; the default password tried | `t01_environment.test.sh`, `t26_broker_password.test.sh` |
| A stranger gets nothing | Every address there is, without signing in | `EveryEndpointTest` |
| Nobody goes beyond their role | Every address, as each role | `IdentityProviderSignInTest` |
| Another website cannot use your sign-in | Changes with no token, and from other origins | `IdentityProviderSignInTest` |
| A website cannot pose as CKA's address | Other names, two names, forwarded names | `AllowedHostsTest` |
| Only the right key opens the assistant's door, and nothing else | None, wrong, two at once, in the address, and a signed-in administrator without it | `AssistantKeyTest` |
| Nothing in CKA changes or removes an audit step | Every page as administrator, the acting tools, and every event again in reverse; earlier steps compared whole. **New test**, already safe | `FullyFooledTest` |

## What an attacker could still do

**By speaking in a meeting, or by editing the recordings folder**

- Put a wrong comment on up to 10 tickets for each meeting, without a person. Nothing limits how many files, and so meetings,
  they add, or what the models then cost. Each comment gives the meeting's title, its date and where its note
  is. In a public repository anybody can read that.
- Get a close proposed. A person who approves without reading closes the ticket. CKA does not check who spoke.
- Make a summary say anything. People and assistants read it. No ticket is judged from it.
- Hide a little text from people. Persian, Hindi and emoji need a few invisible characters, so those stay.
- Tell an assistant to use its *other* tools, such as email. CKA marks speech as speech and can do no more.

**By writing a ticket,** which anybody can in a public repository

- Raise that ticket's score, and raise or lower others'.
- Stop CKA from commenting on a ticket, by copying its hidden marker into a comment there.

**With the assistant's key**

- Read every meeting.
- Approve every comment that waits, turn proposals down, link a mention to the wrong ticket, which comments there, give up on
  failed comments, and have a failed meeting judged again. The key does not say who used it.

**With an account on the computer that CKA runs on**

- Read every note.
- Attach to the debug ports, read every key and run code as CKA. With RabbitMQ's password from there, forge events, which can
  lead to comments. The production image is to have no debug ports.
- **Change or remove any audit step, unnoticed.** The audit trail is a table in the database file and has no seal.
  What protects it is who can write to that file: its permissions, and that CKA itself only ever adds. The planned
  way to delete a meeting will be the one exception: it replaces the words and records who asked.

**With the disk, or a backup of it**

- **Read every key and password** in `data/secrets`. They are not encrypted.
- Read transcripts in the notes, the passage behind each proposal, and whole transcripts for a step that failed.
- Read transcripts that RabbitMQ has finished with. It can keep them in its files for months, after a restart too. Another
  CKA session saw this on version 4.4; no test here repeats it. Deleting a note does not remove them. Encrypt the disk.

## Not proven

- **How often a real model is fooled.** [The evals](evals.md) measure that.
- How a real assistant behaves when a transcript gives it orders.
- Real GitHub, Google and identity provider accounts. Nothing was sent to any of them.
- That no other attack exists. These are the ones we thought of.

## If you change this

A new way for text to come in, or for CKA to act, needs a row here and a test. A row whose test is deleted goes too.
