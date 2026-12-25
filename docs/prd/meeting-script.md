[← Back to the CKA PRD](../../README.md)

# CKA MVP: meeting script

The Google Meet call the demo processes ([T22](mvp-tickets.md#t22-meeting-script-for-the-recording-that-gets-parsed)).
[`demo-script.md`](demo-script.md) is what gets said *about* it afterwards. Everything here is invented:
a small team building the app for a tool-lending library.

> [!NOTE]
> Delivery material, not a numbered PRD section, so editing it needs no version bump. Never use it as
> eval data: it was written to provoke known outcomes.

## Before the call

1. **Seed the [issues](../../app/backend/src/main/resources/demo/issues.json) first.** They are created in
   order in an empty repository, so they are always numbers 1 to 40, and a reset never changes them
   ([T19 brief](../delivery/briefs/T19.md)). A test keeps the numbers below in step with that file.
2. **Three people, about six minutes.** Ana is the product owner, Ben does the back end, Cat does the
   front end and spends time with the volunteers. Nobody is called by name, because Meet labels each
   line with the reader's own account name. Everyone must be happy for that name to appear in the demo.
3. **Title the event "Sprint Refinement"**, which is how CKA picks the prompt. Turn on recording and
   transcription, in English. Everyone wears a headset.
4. **Check the scores first**: see [below](#if-a-line-lands-somewhere-else).
5. **Do a 30-second test call.** Read the two "rubber duck" lines that have a number, then open
   the transcript. The number has to be there in digits and in the same sentence as the phrase. If Meet
   wrote "thirty-seven", CKA will not see the request.

## While reading

- Read it through once, then say it your own way. Umms, overlaps and laughing are fine. Changing a
  ticket number, or adding a ticket, is not.
- Say "for the rubber duck, please close" and the number in **one breath**. A pause can become a full
  stop, and CKA only looks inside one sentence.
- Say numbers as a whole: "thirty-seven", not "three seven".
- Nobody reacts to Ben's last "please close". It is the wrong ticket, and nobody notices.

## The script

### 0:00 Joining

**ANA:** Is it recording? There's a red dot. Okay, I think it's recording.

**BEN:** Can you hear me? I'm on the other headphones.

**ANA:** Yeah, you're fine.

**CAT:** Sorry, sorry. The car park's pitch black, I just walked into a bollard.

**ANA:** Still?

**CAT:** Still! The council have had a ticket open for those lights since October, apparently.

**BEN:** Course they have.

**ANA:** Right. Refinement. I've got to be gone by half past, so let's just go down the list.

### 0:30 Scanner and deposits

**ANA:** 23, the barcode scanner. How did that go?

**CAT:** Yeah, good. I had a play with it on Tuesday. It basically pretends to be a keyboard. You scan the
drill, it types the number in and presses enter.

**BEN:** Oh, nice. So there's nothing to install.

**CAT:** Nothing. The only annoying bit is if you've clicked somewhere else first, it types it in there
instead. I put a barcode in somebody's surname.

**ANA:** Okay, so how big is it?

**CAT:** Two days? Call it three. I want to stop the surname thing.

**BEN:** Three's fair.

**ANA:** Three. And then 26, deposit refunds. Remind me?

**BEN:** Yeah, the refunds. Card runs out while they've still got the tool, so when we go to give them the
deposit back it just, it fails.

**ANA:** Does that actually happen much?

**BEN:** Four last month? It's not loads. But it's their money, so they ring up.

**CAT:** They don't ring up, they come to the desk.

**BEN:** They come to the desk, sorry. Anyway, I checked, and we can refund to a different card. We just
have to ask them for one, so there's a screen in it as well.

**CAT:** I can do the screen. It's pretty much the one we've got for adding a card.

**ANA:** Is that two tickets, then?

**BEN:** Nah, leave it as one. Three days? Ish.

### 2:10 Return dates

**ANA:** Okay. I've put 31, the waiting list, with 32, closed days, because they
both mess about with the return date.

**BEN:** They do, yeah. I'd do closed days first. Right now it'll happily tell you to bring a ladder back
on Christmas Day.

**CAT:** We had that on the bank holiday. They came in the next day and there's a ladder up against the
door.

**ANA:** Oh no.

**BEN:** And the waiting list has to know when a thing's really coming back, so it sort of sits on top.

**ANA:** Do they both fit, though?

**BEN:** Um. No. I don't think so. Probably not both.

**ANA:** Fine. Closed days now, waiting list after. What about 61, who's got that?

**CAT:** That's me. Not started. I need an afternoon in the branch with it, really.

**ANA:** This week?

**CAT:** Thursday, hopefully.

### 3:10 Odds and ends

**CAT:** Oh, while I remember, somebody on the desk was asking about the photo thing again.

**ANA:** Which photo thing?

**CAT:** It's in the pile somewhere. I said I'd bring it up, so, I've brought it up.

**BEN:** Did we not do that?

**CAT:** I don't think anyone's looked at it.

**ANA:** Okay, not today, but I'll dig it out.

**BEN:** Can I do a quick one? Search. If you spell the tool wrong you get nothing back. Just an empty
page. And I had a look, and it's more or less a setting, so it'd put up with a typo.

**CAT:** Oh, please. Nobody can spell secateurs.

**ANA:** I can't spell secateurs. Go on, stick it in.

### 4:00 Safety notes

**ANA:** Last big one, 28, the safety notes. I really want this in.

**CAT:** Is that the thing that's meant to come up before you hand over a power tool?

**ANA:** Yeah. So you can't lend somebody a chainsaw until you've gone through it with them. The insurers
have asked me about it twice now.

**BEN:** Does the customer tick something, or

**CAT:** No, it'd be us, wouldn't it? Whoever's on the desk.

**ANA:** Whoever's on the desk, yeah. And we keep who ticked it.

**BEN:** Okay. That's not bad, I don't think. Couple of days. I can start it Monday.

**ANA:** Please.

### 4:40 Clearing up

**ANA:** Is there anything we can shut before I go?

**BEN:** Yeah, the reminder emails, the double ones. The fix went out last week and I've not seen one
since. For the rubber duck, please close that one.

**ANA:** Which one's that?

**BEN:** Oh, number. Sorry. For the rubber duck, please close 37.

**CAT:** I still can't believe we went with the duck.

**ANA:** You voted for it.

**BEN:** And the double booking's done. I had two laptops both trying to reserve the same drill for the
same day, and only one ever got it, so.

**ANA:** Oh, brilliant. Do that one too, then.

**BEN:** For the rubber duck, please close 28.

**ANA:** Lovely. So next sprint is the scanner, deposits, closed days and the safety notes. What have I
missed?

**CAT:** Search.

**ANA:** Search. Thank you. Right, I've got to run. How do I stop this thing?

**BEN:** Three dots.

**ANA:** Got it. Bye!

---

## What each line should do

**These are expectations, not results.** No real model has scored this meeting yet. The rules are the ones decided in the [T08 brief](../delivery/briefs/T08.md): 90% and over
comments automatically, 50% to 90% waits in triage, under 50% is ignored, and closing a ticket always
waits for a person.

| Line | Ticket | Expected outcome | Why |
|---|---|---|---|
| "The council have had a ticket open for those lights" | none | **Unmatched mention.** Dismiss it | It is a real ticket, but the council's |
| "23, the barcode scanner" | **23** Support the handheld barcode scanner at the front desk | Automatic comment | Number, name and a real discussion |
| "26, deposit refunds" | **26** Deposit refunds fail if the member's card has expired | Automatic comment | The same |
| "31, the waiting list, with 32, closed days" | **31** Waiting list for tools that are out on loan<br>**32** Closed days are ignored when setting a return date | Automatic comment on **each** | Two tickets in one sentence, each scored on its own |
| "What about 61, who's got that?" | none | **Unmatched mention.** Link it to **16** Self-service kiosk freezes when the wifi drops | There is no 61. Ana swapped the digits |
| "the photo thing again" | **21** Let volunteers attach a photo when a tool comes back damaged<br>**20** Show more than one photo of each tool | **Triage: proposed comment** on either or both | Two tickets are about photos and nobody says which. Accept 21, since the desk was asking; reject 20. "In the pile somewhere" may also become a third unmatched mention. Dismiss it, unless it shares an entry with 61: then link that to 16 |
| "If you spell the tool wrong you get nothing back" | **29** Catalogue search finds nothing when a tool is misspelt | Automatic comment | No number: described closely enough to stand alone |
| "28, the safety notes" | **28** Show safety notes before a power tool is lent | Automatic comment | Number, name and a real discussion |
| "For the rubber duck, please close that one" | none | Nothing is proposed | The phrase without a number is ignored on purpose. 37 still gets its automatic comment |
| "For the rubber duck, please close 37" | **37** Return reminder email is sent twice | **Triage: proposed close.** Accept | The phrase and the right number in one sentence |
| "And the double booking's done" | **34** Two members can reserve the same tool for the same day | Automatic comment | Described closely. It stays open, because its number was never said |
| "For the rubber duck, please close 28" | **28** Show safety notes before a power tool is lent | **Triage: proposed close. Reject** | The wrong but real number. Ben means 34 and says the ticket they had just been talking about, which he starts on Monday |

The other issues are never mentioned, so nothing should happen to them.

**Why the wrong number is in a "please close".** In an ordinary sentence, a wrong number could score over
90%, and the comment would go on the wrong ticket with nothing for anyone to reject. That is a real
weakness of automatic comments, and worth saying if asked. A close always waits for a person,
however high the score.

## If a line lands somewhere else

Test before booking the call: put the dialogue in the watched folder as a Google Doc named
`Sprint Refinement - Transcript`, with the readers' real account names and a timestamp line every minute, as Meet writes
it. CKA reads each title once, so before every new run, and before the real call, take the document out of the folder,
[reset the demo](../delivery/walkthroughs/T19-2.md), and put it back. CKA scores about 1,000 characters at a time, so
different names move the cuts. Change the words, never the
thresholds, and run it again. Change the same words in the table above too, or the test fails.

| What happened | Change |
|---|---|
| The photo thing scored 90% or more | Make it vaguer: "somebody on the desk was asking about that thing again, with the pictures" |
| The photo thing scored under 50% | Add one detail: "the photo thing, for when stuff comes back" |
| A plain mention went to triage | Say more of the issue's title in that line |
| The missing number was not recorded, or was matched to a real ticket | Say "ticket" before the number. If it matched, cut "with it" and the branch from Cat's answer |
| The car park was not recorded | "The council have got their own ticket for it, it's been open since October" |
| A close was not proposed | Open the meeting in CKA: "What CKA did" says why. Then look at the transcript: digits, and one sentence. Then check the ticket itself scored at least 50%, because below that the request is ignored too. If it did not, say more of its title just before the request |

---

← Back to the PRD: [README](../../README.md) · Related: [Demo script](demo-script.md) · [MVP ticket breakdown](mvp-tickets.md) · Ticket: [#25](https://github.com/JamesTwisleton/capture-knowledge-action/issues/25)
