# T08 walkthrough: the eval set and its scoring

**Doing the blind check? Do not open `~/cka-eval-answers-do-not-open/` until your sheet is committed.**
This page is safe to read first.

[Plan](../evals.md) · [files and commands](../../../app/backend/evals/AGENTS.md) ·
[labelling rules](../../../app/backend/evals/LABELLING.md)

## The one-page brief

**Purpose.** CKA will comment on tickets by itself when a model is 90% sure. Nobody yet knows whether
that model is any good, or whether its 90% means 90%. This adds invented meetings with known answers, and
a program that scores anything against them the same way. It measures two simple methods without AI, to
give a model something to beat. **No model has been measured.** Nothing here ships or runs in the app.

**What the baselines show**, on the held-out half. Brackets are 95% intervals.

| | Comments automatically | Of those, right | Mentions found at all |
|---|---|---|---|
| Ticket numbers | 3 | 2 of 3 | 6% (3–10%) |
| Title words | 81 | 54% (41–67%) | 44% (36–51%) |

Title words made no mistake while tuning, 9 right out of 9 (63–100%), and is wrong nearly half the time on
the held-out half. The halves differ in subject, wording and list size, so this does not say why. It does
show why the figure to quote comes from a half nobody tuned on.

**Risks.**

| What could go wrong | What limits it |
|---|---|
| The drafted answers are wrong, so every figure is | Your blind check. Until then a second agent has checked them, and it shares the author's blind spots |
| The set is too easy for LLMs, because one wrote it | The author is named, and the plan says how to read high scores. **Not solved** |
| Somebody trusts a figure the data cannot support | Every share has a count and an interval; bands say "too few to read"; "90% means 90%" is decided by an interval |
| Somebody tunes on the held-out half | One run per version, from committed code. It cannot stop a person reading the files |
| You see the answers before labelling | Only their fingerprint is in Git |

**What proves it.** The code was broken on purpose in 60 ways, one at a time, and a named test failed each
time; the table is in the PR. The scoring is tested with contenders whose results can be worked out by hand: a perfect
one, one that says yes to everything, one that is exactly wrong, and a mixture.

**What reviewers found.** The first version's sheet could misplace answers, and its halves shared
storylines. The statistician found that the confidence verdict counted answers without looking at them, and
four rules no test covered. The last reviewer found that a sheet could be scored against the wrong passages
if the answers changed in between. All are fixed; every finding is in the PR, with what was rejected and why.

**Say it in your own words to merge:** what this PR is for, and which risk above worries you most.

## The idea that matters

**The contender's answers and our verdict on them are kept apart.** A results file holds what the
contender said, never whether it was right. If you find a wrong answer in the key, correct it and
write the reports again; nothing has to be run, or paid for, twice. It also means nobody has to trust
a report: it can be produced again from the results file and the key, and a test does exactly that.

## The statistics, from the beginning

**Precision and recall.** Suppose 10 tickets were discussed, and a contender names 8, of which 6 are
right. Precision is 6 of 8: can I trust what it says? Recall is 6 of 10: does it miss things? Each is
easy to fake alone. Name one certain ticket and precision is perfect; name every ticket and recall is.

**At 90% and at 50%.** CKA comments by itself from 90%, and asks a person from 50%. So precision at
90% is about wrong comments nobody checked, and recall at 50% is about what is lost for good.

**Honest confidence (calibration).** Take every time it said about 90%. If it was right about 90% of
those times, its confidence means something. The report groups answers into bands and shows what it
said beside how often the ticket really was discussed.

**A 95% interval.** Three right out of three is "100%", and so is 300 out of 300, but you would not
bet the same on both. The interval is the range of true values that could easily have produced what
we saw: 17–100% for the first, if they came from three meetings, and 97–100% for the second, from
twenty. Read the interval, then the percentage.

**Why intervals count meetings.** Passages of one meeting share speakers and subjects, so a contender
that misunderstands one often misunderstands the next. Ten passages from one meeting are worth less
than ten from ten meetings. The code measures how much results bunch by meeting, works out how many
*independent* passages the data is worth, and uses that smaller number. With few meetings the bunching
can look like nothing by luck, so a modest amount (a correlation of 0.1) is always assumed. That
number is a judgement, not a measurement.

**Zero is not never.** No wrong comments in 20 meetings is still consistent with a true rate of 18 in
100, if mistakes come one at a time. If one bad meeting brings several at once, and you have not met such
a meeting yet, it could be higher still. No formula can see a burst that has not happened.

**Why the number of tickets matters.** Each passage is compared with every ticket. A method that is
wrong once in 1,000 questions sounds excellent, and makes 15 mistakes in an hour's meeting of 50
passages against 300 tickets. So the report states wrong comments, and roughly what they would be for other list sizes.

**Cohen's kappa.** Most tickets are not discussed in most passages, so two people answering "no" to
everything would nearly always agree. Kappa removes the agreement that chance would produce: 1 is
perfect, 0 is no better than chance.

**Why the blind sheet has two columns.** A plain draw of 60 could miss the rare, hard kinds of passage,
so the sheet takes four of every kind first. Plain agreement on it would then say too much about the
rare ones. The second column counts each kind by its real share of the half. Quote that one. The
price is precision: 60 passages drawn this way are worth about 48 drawn plainly.

## Reading order

1. `evals/LABELLING.md`: what "discusses" means. Every figure rests on it.
2. `Contender`: the one interface, and what a contender is not told.
3. `EvalSet` and `Key`: the questions and the answers, and how the answers are kept out of Git.
4. `Run`: asking, timing, and the results file.
5. `Report`: from raw answers to the tables. Start at the constructor, then `harm`.
6. `Interval`: the only real mathematics. `IntervalTest` beside it shows what each part is for.
7. `BlindCheck`: `draw`, then `agreement`.
8. `TicketNumberMatch` and `TitleWords`: the baselines. `Evals`: the commands.

## Evidence

| Check | Result |
|---|---|
| Second agent labelling every passage blind | Tuning: the same on 198 of 199. Held-out: 276 of 277. Both differences were settled its way. Four tuning passages were added later and have had no second labeller |
| Trial of the sheet by an agent that saw only it and the rules | Read back correctly; the same as the draft on 60 of 60 |
| Intervals, on 2,000 simulated sets with a known truth | Contain it 97% of the time, at true rates of 70% and 90%, when a correlation of 0.2 ties each meeting together |
| Host suite, with a real RabbitMQ | 209 passed at the second review; 211 at `@C@` |
| Linux container suite, without the broker tests | 199 run, 3 skipped for want of the answers, at `@C@` |
| Any model | **Not run.** The code is being built separately |
| Blind check by a person | **Not done yet** |

**These figures are the baselines' only.** Ticket numbers mostly measures how often the invented people
say a number, which was the author's choice.

## Still weak

- **It may be too easy.** Two agents that never saw the answers agreed with nearly all of them. If every model scores near
  100%, the set cannot rank them.
- **One author**, Claude Opus 5.6, wrote the meetings, the tickets and the answers. The blind check tests
  the answers; nothing tests whether real meetings sound like this.
- **Each held-out ticket is discussed about once**, in short meetings. Production keeps the best score
  of many passages, so wrong comments in long meetings are extrapolated, not measured.
- **Intervals are too narrow when mistakes come in bursts.** In the statistician's simulations, if 2% of
  meetings bring five wrong comments each and the rest none, the "95%" interval holds the truth 62% of the
  time. The report warns of it. The baselines' mistakes are spread out.
- **One organisation per half.** Intervals cover "other meetings like these", not "other companies".
- **Three tests are skipped in CI** until the answers are committed: that the key is complete, that both
  halves have every kind of passage, and that committed reports match their results. They pass locally.
- Comparing two contenders, and two runs of the same one, is not built yet.

## Check yourself

1. A contender gives every ticket 95%. What are its recall, its precision and its 95–100% band?
2. You find a mistake in the answer key after paying for a Jev run. What do you do, and what does it cost?
3. Jev gets 92% (80–97%) and the LLM 88% (75–95%). Is Jev better?
4. Why do the halves have different tickets, and not only different meetings?
5. The second agent agreed on all but one answer. Why is the blind check still needed?

<details><summary>Answers</summary>

1. Recall is 100%. Precision is the share of all questions whose answer is yes, well under 1%. The band
   shows 95% said against under 1% true, so the confidence is worthless although nothing was missed.
2. Correct the key, update its fingerprint, and run `report` on the results file. It costs nothing,
   because the file holds what Jev said and not whether it was right.
3. Not shown by those figures. Compare them on the same passages, because both faced the same easy and
   hard ones, and look at where they differ.
4. A prompt tuned on one list could learn its vocabulary. With the same tickets in both halves, the
   held-out figures would reward that.
5. The second agent is the same model as the first, and shares its blind spots. It shows the rules are
   clear, not that a person would agree.

</details>
