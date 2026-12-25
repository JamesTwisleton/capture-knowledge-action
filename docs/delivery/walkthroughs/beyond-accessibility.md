# Walkthrough, beyond scope: every page by keyboard, screen reader and touch

No ticket asks for this. Built on [T19-3](T19-3.md), so that it covers every page there is.

## The brief

**Purpose.** An approver may be blind, may not use a mouse, or may be on an iPad. CKA asks them to decide about closing
tickets, so they must know which ticket they are answering, and what became of it.

**What changes when this merges.** The pages look almost the same.

| Before | Now |
|---|---|
| Every page had the same title, so a screen reader said nothing when you changed page | Each has its own, and it is said. A meeting's name is said when it has loaded |
| A list that could not be read said so only on the screen | It is said aloud, and when CKA has stopped, that is said once for the whole page |
| A new proposal arrived in silence | "1 more under Waiting for an answer" is said aloud |
| After "Accept 3 comments", "Dismiss" on a message, a stuck meeting's "Try again" or a failed "Save", the keyboard lost its place | It stays beside what was pressed |
| Ticket links were 18 points high, and "Sign in" 20 | At least 44 on a touch screen |
| The box to type or choose in, and the tab you are on, were almost invisible to weak eyes | Their edges are clear |
| Zoomed in four times, the bar at the top covered half the screen | It scrolls away when the screen is that low |

**Already right, and now checked:** names, headings, contrast of text, no part wider than the screen when zoomed, and no
state shown by colour alone. Nothing on the pages moves, so there is nothing to switch off for "reduce motion".

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| A bigger target makes a mistaken press easier | Only links to a ticket, "Sign in" and the fold-outs grew. None of them changes anything. No button that decides moved or grew |
| Moving the focus scrolls the page under a finger | It never scrolls |
| Holding Enter presses a button that no longer goes away, again and again | A held key presses once; tested |
| A screen reader is told too much | Only news is said: a new thing once, and a failure once until it changes |
| A later page forgets all this | The check finds pages by their folders, so a new one fails until it passes |

**Proof.** Every page, in each of ten states, at three sizes, against the rules of WCAG 2.2 AA that a program can check,
in CI. Each change above has a test that was seen failing with the code broken; the table is in the PR.
**Not proven: a real screen reader.** A program finds perhaps half of what is wrong. The list below is for the rest.

**Say it in your own words to merge:** what the check cannot tell you, and so why the list below matters.

## Ten minutes on a real iPad, when CKA can be opened there

CKA answers only on the Mac today, so this waits for the deployment (T27). Use demo mode. To start and stop VoiceOver,
say "Hey Siri, turn on VoiceOver". Swipe right for the next thing, and tap twice to press it.

1. **Status.** Swipe from the top. Is each connection said with its state, "Tickets, Working"?
2. **Go to Triage** by its tab. Do you hear "Triage"?
3. **Look away from the screen**, and swipe to a proposal. Can you tell which ticket, which meeting and what will happen?
4. **Swipe to its buttons.** Does "Accept" say which ticket?
5. **Reject it.** Do you hear what became of it, and does the next swipe carry on from there?
6. **Press "Accept 3 comments".** Do you hear what became of each?
7. **Wait on Triage** while somebody else's meeting comes in. Do you hear "1 more under"?
8. **Prompts, Edit, then Cancel.** Does the keyboard come and go, and are you back at that prompt?
9. **Switch the Mac's back end off.** Do you hear "Cannot connect", and not again every three seconds?
10. **Turn VoiceOver off**, and set the page to 200% with the aA button. Can you read and press everything?

Anything that is said twice, in the wrong order or not at all is worth writing down with the step's number.

## The idea that matters

**A screen reader announces only what changes in a place that was already there.** So the empty element that will say "cannot
connect" is on the page from the start. And when a pressed button goes away, the keyboard goes with it unless the page
first puts it somewhere else.

## Reading order

1. `tests/accessibility.spec.ts`: `PAGES`, `STATES`, then the tests under them.
2. `components/Section.tsx`: `useArrivals`.
3. `app/triage/waiting.tsx`, `app/stuck-meetings.tsx`: where the focus goes.
4. `app/globals.css`.

## What it reads, writes, stores and sends

Nothing new. The check uses axe-core, which is a test tool under the MPL 2.0 licence, 3.4 MB. It is not in the product.

## Still weak

- **An accept of yours that fails is said twice**: on its card, and as "1 more under Failed".
- **After "Dismiss" on a message that an answer failed**, the focus goes to the empty place where that card's answer will be.
  VoiceOver may say nothing there. If you meet one in the list above, note it.
- **A long ticket title is cut after two lines**, sooner when zoomed. The whole of it is on the ticket. Showing it all
  would push the buttons down when it arrives, under a finger.
- **A network that hangs, and does not refuse,** is said once for each part of the page: up to seven times in a row.
- **"Try again" on an iPad**: if you swipe on to plain text before CKA has answered, you are taken to the answer.
- **The exact time of "5 minutes ago"** shows only under a mouse.
- **A meeting that becomes stuck** is not announced; proposals, failures and unmatched mentions are.
- **Links inside a note** are as high as its text, which the rules allow.
- **Safari's own text size** (Settings, not aA) does not change the page.

## Check yourself

1. Somebody adds a page and does not think about any of this. What happens?
2. Why is a button that is sending "aria-disabled" and not "disabled"?
3. The check passes. Can a blind approver use CKA?

<details><summary>Answers</summary>

1. The check finds it by its folder, opens it in every state, and fails if it has no title, for one.
2. A disabled button cannot hold the keyboard's place, and a screen reader may be sent back to the top of the page.
3. Nobody knows until somebody tries. The check finds what a program can see, and not whether it makes sense aloud.

</details>
