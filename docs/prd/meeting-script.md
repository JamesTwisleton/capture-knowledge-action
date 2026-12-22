[← Back to the CKA PRD](../../README.md)

# CKA MVP: meeting script

The Google Meet call the demo processes ([T22](mvp-tickets.md#t22-meeting-script-for-the-recording-that-gets-parsed)).
[`demo-script.md`](demo-script.md) is what gets said *about* it afterwards. Everything here is invented:
a small team building the app for a tool-lending library.

> [!NOTE]
> Delivery material, not a numbered PRD section, so editing it needs no version bump. Never use it as
> eval data: it was written to provoke known outcomes.

## Before the call

1. **Get the numbered copy.** A ticket appears below as its key in double braces, because GitHub
   chooses the numbers. Once the [issues](../../app/backend/src/main/resources/demo/issues.json) are
   seeded, this prints the script with real numbers:

   ```bash
   app/scripts/fill-meeting-script.sh JamesTwisleton/cka-demo > ~/Desktop/meeting-script.md
   ```

2. **Three people, about six minutes.** Ana is the product owner, Ben does the back end, Cat does the
   front end and spends time with the volunteers. Nobody is called by name, because Meet labels each
   line with the reader's own account name. Everyone must be happy for that name to appear in the demo.
3. **Title the event "Sprint Refinement"**, which is how CKA picks the prompt. Turn on recording and
   transcription, in English. Everyone wears a headset.
4. **Do a 30-second test call first.** Read the two "rubber duck" lines that have a number, then open
   the transcript. The number has to be there in digits and in the same sentence as the phrase. If Meet
   wrote "fifteen", CKA will not see the request.

## While reading

- Read it through once, then say it your own way. Umms, overlaps and laughing are fine. Changing a
  ticket number, or adding a ticket, is not.
- Say "for the rubber duck, please close" and the number in **one breath**. A pause can become a full
  stop, and CKA only looks inside one sentence.
- Say numbers as a whole: "fifteen", not "one five".
- Nobody reacts to Ben's last "please close". It is the wrong ticket, and nobody notices.

## The script

### 0:00 Joining

**ANA:** Is it recording? There's a red dot. Okay, I think it's recording.

**BEN:** Can you hear me? I'm on the other headphones.

**ANA:** Yeah, you're fine.

**CAT:** Sorry, sorry. The car park's pitch black, I just walked into a bollard.

**ANA:** Still?

**CAT:** Still! The council have had a ticket open for those lights since October, apparently.

**BEN:** Any year now, then.

**ANA:** Right. Refinement. I've got to be gone by half past, so let's just go down the list.

### 0:30 Scanner and deposits

**ANA:** {{barcode-scanner}}, the barcode scanner. How did that go?

**CAT:** Yeah, good. I had a play with it on Tuesday. It basically pretends to be a keyboard. You scan the
drill, it types the number in and presses enter.

**BEN:** Oh, nice. So there's nothing to install.

**CAT:** Nothing. The only annoying bit is if you've clicked somewhere else first, it types it in there
instead. I put a barcode in somebody's surname.

**ANA:** Okay, so how big is it?

**CAT:** Two days? Call it three. I want to stop the surname thing.

**BEN:** Three's fair.

**ANA:** Three. And then {{deposit-refund}}, deposits.

**BEN:** So this is when somebody's card runs out while they've still got the tool, and then we can't give
them their deposit back.

**ANA:** Does that actually happen much?

**BEN:** Four last month? It's not loads. But it's their money, so they ring up.

**CAT:** They don't ring up, they come to the desk.

**BEN:** They come to the desk, sorry. Anyway, I checked, and we can refund to a different card. We just
have to ask them for one, so there's a screen in it as well.

**CAT:** I can do the screen. It's pretty much the one we've got for adding a card.

**ANA:** Is that two tickets, then?

**BEN:** Nah, leave it as one. If it gets horrible I'll split it.

### 2:10 Return dates

**ANA:** Okay. I've put {{waiting-list}} and {{closed-days}} together, the waiting list and the closed
days, because they both mess about with the return date.

**BEN:** They do, yeah. I'd do closed days first. Right now it'll happily tell you to bring a ladder back
on Christmas Day.

**CAT:** Somebody did turn up on the bank holiday. With a ladder.

**ANA:** Oh no.

**BEN:** And the waiting list has to know when a thing's really coming back, so it sort of sits on top.

**ANA:** Do they both fit, though?

**BEN:** Um. No. I'd rather say no and be wrong.

**ANA:** Fine. Closed days now, waiting list after. What about {{no-such-ticket}}, who's got that?

**CAT:** That's me. I haven't started. I need to go and sit in the branch for an afternoon to do it
properly.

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

**ANA:** Last big one, {{safety-notes}}, the safety notes. I really want this in.

**CAT:** Is that the thing that comes up before you hand over a power tool?

**ANA:** Yeah. So you can't lend somebody a chainsaw until you've gone through it with them. The insurers
have asked me about it twice now.

**BEN:** Do they tick something, or does it just come up?

**ANA:** They tick it, and we keep who ticked it.

**BEN:** Okay. That's not bad. Couple of days. I haven't touched it yet, but I can start it Monday.

**ANA:** Please.

### 4:40 Clearing up

**ANA:** Is there anything we can shut before I go?

**BEN:** Yeah, the reminder emails. Everyone was getting two, because it was running twice. That went out
last week and nobody's had a double since. For the rubber duck, please close that one.

**ANA:** You have to say the number.

**BEN:** Oh, yeah. For the rubber duck, please close {{duplicate-reminders}}.

**CAT:** I still can't believe we went with the duck.

**ANA:** Well, nobody says it by accident.

**BEN:** And the double booking's done as well, where two people could reserve the same thing for the same
day. I sat there with two laptops trying to break it, and I couldn't.

**ANA:** Oh, brilliant. Do that one too, then.

**BEN:** For the rubber duck, please close {{safety-notes}}.

**ANA:** Lovely. So next sprint is the scanner, deposits, closed days and the safety notes. What have I
missed?

**CAT:** Search.

**ANA:** Search. Thank you. Right, I've got to run. How do I stop this thing?

**BEN:** Three dots.

**ANA:** Got it. Bye!

---

## What each line should do

**These are expectations, not results.** The code that scores mentions was not finished when this was
written. The rules are the ones decided in the [T08 brief](../delivery/briefs/T08.md): 90% and over
comments automatically, 50% to 90% waits in triage, under 50% is ignored, and closing a ticket always
waits for a person.

| Line | Ticket | Expected outcome | Why |
|---|---|---|---|
| Ana, the barcode scanner | `barcode-scanner` | Automatic comment | Number, name and a real discussion |
| Ana, deposits | `deposit-refund` | Automatic comment | The same |
| Ana, "together, the waiting list and the closed days" | `waiting-list`, `closed-days` | Automatic comment on **each** | Two tickets in one sentence, each scored on its own |
| Ben, "Search. If you spell the tool wrong" | `search-spelling` | Automatic comment | No number: described closely enough to stand alone |
| Ana, the safety notes | `safety-notes` | Automatic comment | Number, name and a real discussion |
| Cat, "the photo thing" | `damage-photos`, perhaps `tool-gallery` | **Triage: proposed comment** on either or both | Two tickets are about photos and nobody says which. Accept `damage-photos`, since the desk was asking; reject the other |
| Ben, "please close that one" | none | Nothing is closed or proposed | The phrase without a number is ignored on purpose. `duplicate-reminders` still gets its automatic comment |
| Ben, "please close" the reminders | `duplicate-reminders` | **Triage: proposed close.** Accept | The phrase and the right number in one sentence |
| Ben, the last "please close" | `safety-notes` | **Triage: proposed close. Reject** | The wrong but real number. Ben means `double-booking` and says the ticket they had just been talking about, which nobody has started |
| Ben, "the double booking's done" | `double-booking` | Automatic comment | Described closely. It stays open, because it was never named |
| Ana, "who's got that?" | none | **Unmatched mention.** Link it to `kiosk-offline` | The number does not exist. Cat knows which one she means, and so does whoever does the triage |
| Cat, the car park lights | none | **Unmatched mention.** Dismiss it | It is a real ticket, but the council's |

The other issues are never mentioned, so nothing should happen to them.

**Why the wrong number is in a "please close".** In an ordinary sentence, a wrong number could score over
90%, and the comment would go on the wrong ticket with nothing for anyone to reject. That is a real
weakness of automatic comments, and worth saying if asked. A close always waits for a person, whatever
the score.

## If a line lands somewhere else

Test before booking the call: put the numbered dialogue in as a transcript. Change the words, never the
thresholds, and run it again.

| What happened | Change |
|---|---|
| The photo thing scored 90% or more | Make it vaguer: "somebody on the desk was asking about that thing again, with the pictures" |
| The photo thing scored under 50% | Add one detail: "the photo thing, for when stuff comes back" |
| A plain mention went to triage | Say more of the issue's title in that line |
| The missing number was not recorded, or was matched to a real ticket | Say "ticket" before the number. If it matched, cut Cat's line about the branch |
| The car park was not recorded | "The council have got their own ticket for it, it's been open since October" |
| A close was not proposed | Look at the transcript first: digits, and one sentence. Then make sure nothing else is in that sentence |

---

← Back to the PRD: [README](../../README.md) · Related: [Demo script](demo-script.md) · [MVP ticket breakdown](mvp-tickets.md) · Ticket: [#25](https://github.com/JamesTwisleton/capture-knowledge-action/issues/25)
