# CKA and what you could use instead

For James, before presenting CKA. **The vendor pages linked here were read on 24 December 2026, except
Verbatim's, read on the 25th.** Some pages show their own date, which is given where it matters. "Not stated" means the linked pages do not
say. No product was tried. CKA is described as built at `c8167197`, except running it on a server, which was added
later.

## The answer

**The gap is small, and it is not the idea.** Matching what a meeting said to the tickets a team already has is on sale:

- [note1](https://note1.ai/integrations/github) takes the action items from a meeting, finds the matching GitHub issue
  and comments on it with the speaker's words and a link to the meeting. If unsure, it asks a person.
- [Tactiq](https://tactiq.io/tickets) matches the discussion to existing tickets in Jira, Linear, Asana or ClickUp,
  with no ticket number said aloud. It links them in its own notes, drafts a change to a ticket when you ask, and
  writes nothing until you approve.
- [Jira with
  Loom](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/)
  suggests changes to existing tickets after a meeting, and a person accepts or discards each one.

**The closest in spirit is not for sale.** [Verbatim](https://github.com/qatcod/verbatim) is a small open-source project
you run yourself, which can use a local model. It creates GitHub, Jira and Linear issues that carry the words they came
from, and can close the ones it created. People can confirm or dismiss what it found in Slack; its pages do not say that
this must happen before a ticket is created. We did not find it matching a meeting to tickets your team already had, or
commenting on them.

You could also build something close in [n8n](#building-it-from-parts) and host it yourself.

**What CKA has that we did not find stated for any one product** is a combination: open code you run and can change,
which acts on the tickets you already have, and one record for each proposed change that keeps the words, the score,
the model and the decision.

That may matter to an organisation that must answer "why did this ticket change?". **Nothing in this repository shows
that anybody has asked for it.** For most teams, buying is the better choice today. CKA is not finished: no model's
accuracy has been measured in it, it has never run in production, and much of what is described here waits in unmerged
pull requests.

## The nearest three you can buy

| | CKA | note1 | Tactiq | Jira with Loom and Rovo |
|---|---|---|---|---|
| **Does a person approve first?** | **Closing: always. Comments: not always.** At 90% or above, up to 10 a meeting post by themselves; set the limit to 0 and they all wait. From 50% to 90%, a person decides, or an AI assistant if you connect one. Below 50%, CKA does nothing | [Your choice](https://note1.ai/integrations/github): suggest every match, or link strong ones automatically. New issues are created automatically unless you turn that off | [Yes, always](https://tactiq.io/tickets) | [Yes](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/), for each suggestion, or "Accept all" |
| **Can a comment be traced to the words?** | In CKA, yes. **On the ticket, only partly:** a comment names the meeting and a note's file path, which others cannot open. Quoting is off by default. A close leaves no reason on the ticket | [Yes, on the ticket](https://note1.ai/integrations/github): quote, speaker and a link to the meeting | A ticket it creates is [linked to the meeting](https://tactiq.io/tickets). Quote: not stated | Not stated. Suggestions come from the transcript |
| **Is there a record of who approved what? Could it be changed unnoticed?** | **Yes, and yes.** Anyone who can write to the database file could change it, and nothing would show. With a laptop's shared password, everyone is recorded as "local"; on a server, people use your company sign-in, and CKA records the email address of whoever approved or rejected each proposal | [No audit log](https://note1.ai/help/security-privacy-data) (24 December 2026) | Not stated | For AI agents in Jira, approved changes [go in the ticket's history](https://www.atlassian.com/blog/rovo/ai-agents-in-jira?nb=1) (an open beta on 25 February 2026); for Loom's suggestions, not stated. An organisation audit log [needs Guard or Enterprise](https://support.atlassian.com/security-and-access-policies/docs/view-audit-log-activities/). Changed unnoticed: not stated |
| **Published accuracy?** | **None. Not measured yet** | Not stated | Not stated | No figure. Atlassian says [quality may vary](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/) |
| **Where do transcripts go?** | Google, your machine and Anthropic. Also TypeSafe if you choose its model, Jev, and your AI assistant's supplier if you connect one. There is no local model | note1, and [up to eight AI suppliers](https://note1.ai/help/security-privacy-data). You cannot choose the region | Tactiq, and [OpenAI, which it says does not train on the data](https://tactiq.io/buy) | Atlassian, and [outside model suppliers that it says do not store it](https://www.atlassian.com/trust/ai) |
| **Changing product** | Designed for it, **not proven**. Scoring has two choices, Claude or Jev. Everything else has one: Google Meet, Markdown notes, GitHub Issues. The notes are plain files you keep | Works with [Meet, Teams and Zoom, and sends to eight task tools](https://note1.ai/help/connect-slack-and-task-tools). [No whole-workspace export](https://note1.ai/help/security-privacy-data) | Works with [Meet, Teams and Zoom, and four trackers](https://tactiq.io/tickets) | Loom records [Meet, Teams and Zoom](https://support.atlassian.com/loom/docs/set-up-automated-meeting-recording/). The tickets must be in Jira Cloud |
| **Cost** | No licence fee. You pay for models, a machine and somebody's time ([estimate](#what-cka-costs)) | [$16 a seat a month, or $12 paid yearly](https://note1.ai/pricing) (Pro) | [£11.67 a user a month, paid yearly](https://tactiq.io/buy) (Team). Which plans include tickets: not stated | [Jira Standard, $8.48](https://www.atlassian.com/software/jira/pricing), plus [Loom Business + AI, $24](https://www.atlassian.com/software/loom/pricing), per user, paid monthly. Yearly is cheaper |
| **Who runs it?** | You: on your own computer, or on [one server for an organisation](production-environment.md), which nobody has done yet | note1 | Tactiq | Atlassian |

## Other meeting-notes products

Chosen because their own pages describe work with tickets.

| | Spinach | Fireflies |
|---|---|---|
| **Approval** | [Nothing reaches Jira until you click](https://www.spinach.ai/blog/automatically-create-jira-tickets-from-zoom-meeting-notes) to create the ticket (22 December 2026) | [Creates Jira issues automatically](https://guide.fireflies.ai/articles/6214483081-how-to-integrate-jira-with-fireflies). You can also [pick tasks to send by hand](https://guide.fireflies.ai/articles/1746282244-manually-send-fireflies-tasks-to-project-management-tools) |
| **Existing tickets** | [Tags the tickets mentioned](https://www.spinach.ai/integrations), in Jira, Linear and others; its blog says in stand-ups and planning meetings, on paid plans. GitHub: not stated | The Jira guide only describes creating issues. Separately, its assistant can [work with Jira issues](https://fireflies.ai/integrations/collaboration/atlassian) when you ask |
| **Traced to the words** | A line of context goes in the ticket. Quote or speaker: not stated | [Meeting details, times and links go in the issue](https://fireflies.ai/integrations/project-management/jira) |
| **Record of approvals, and could it change unnoticed** | An [audit log is claimed](https://www.spinach.ai/blog/best-ai-jira-automation-from-calls). What it holds, and whether it could change unnoticed: not stated | [Audit logs on Enterprise](https://fireflies.ai/pricing). The rest: not stated |
| **Published accuracy** | No figure for picking the right ticket on these pages | The same |
| **Transcripts** | Spinach, on [Amazon's cloud](https://www.spinach.ai/security) | Fireflies. It says it [does not train on them, and its AI suppliers do not keep them](https://fireflies.ai/security). Private storage on Enterprise |
| **Changing product** | Links to [six project tools](https://www.spinach.ai/pricing) | Links to [many tools](https://fireflies.ai/integrations), and offers an API |
| **Cost** | [$2.90 a meeting hour (Pro), or $29 a user a month, $19 paid yearly (Business)](https://www.spinach.ai/pricing) | [$18 a seat a month, or $10 paid yearly](https://fireflies.ai/pricing) (Pro) |
| **Who runs it** | Spinach | Fireflies |

## Notes built into the meeting tool

You may already pay for one of these. CKA itself reads the notes Google Meet makes, so it is an addition to Meet's, not
a replacement.

| | Google Meet | Microsoft Teams | Zoom |
|---|---|---|---|
| **What happens to actions** | [Can be added to Google Tasks](https://support.google.com/meet/answer/18481437?hl=en). Jira and GitHub: not stated | [Sent to Planner](https://support.microsoft.com/en-us/teams/copilot/facilitator-in-microsoft-teams-meetings). Jira and GitHub: not stated | A ZoomMate workflow can [create a Jira item from a meeting summary, or update a ticket](https://library.zoom.com/ai/ai-whitepaper/zoommate.md). Finding the right existing ticket from what was said: not stated |
| **Approval** | You turn the step on; it can then run for every meeting in a series | You choose "Accept to sync". Tasks you ask for in the chat sync at once (a preview feature) | [Depends on the task](https://library.zoom.com/ai/ai-whitepaper/zoommate.md): some actions run by themselves, some wait |
| **Traced to the words** | [Yes, in the notes](https://workspaceupdates.googleblog.com/2025/02/transcript-citations-take-notes-for-me-google-meet.html): times open the transcript, if transcription is on (February 2025). For a task sent on: not stated | Not stated for a task | Not stated for a ticket |
| **Record of approvals, and could it change unnoticed** | Not stated | Not stated | Not stated |
| **Published accuracy** | No figure. Google says a summary [can be incomplete or wrong](https://support.google.com/meet/answer/14754931) | Not stated | Not stated |
| **Transcripts** | [Stay within your organisation's Workspace](https://knowledge.workspace.google.com/admin/generative-ai/generative-ai-in-google-workspace-privacy-hub), says Google | [Microsoft 365, under its existing commitments](https://learn.microsoft.com/en-us/copilot/plan/microsoft-365-copilot-privacy) | Zoom |
| **Changing product** | Notes are Google Docs | Notes are Loop pages | Not stated |
| **Cost** | Part of [some Workspace plans](https://support.google.com/meet/answer/14754931); [Standard is £11.80](https://workspace.google.com/pricing?hl=en_uk) a user a month, on a yearly commitment | Needs a Copilot licence. For small businesses, [$21 a user a month, paid yearly](https://www.microsoft.com/en-us/copilot/pricing/business), on top of Microsoft 365. $18 for the first year if bought by 31 December 2026 | [$20 a user a month, or $16.67 paid yearly](https://zoom.us/pricing/aic) |
| **Who runs it** | Google | Microsoft | Zoom |

## Building it from parts

| | An assistant with MCP servers | Zapier | n8n |
|---|---|---|---|
| **Example** | Claude with [Zoom's](https://developers.zoom.us/docs/mcp/zoom/) or [Fireflies'](https://docs.fireflies.ai/mcp-tools/overview) server, and [GitHub's](https://github.com/github/github-mcp-server) or [Atlassian's](https://support.atlassian.com/atlassian-ai-gateway/docs/get-started-with-the-atlassian-remote-mcp-server/) | [A new Fireflies meeting](https://zapier.com/apps/fireflies/integrations/github) starts a flow that [comments on a GitHub issue](https://zapier.com/apps/github/integrations) | The same, with an AI step and the [GitHub step](https://docs.n8n.io/integrations/builtin/app-nodes/n8n-nodes-base.github) |
| **Approval** | [Each tool can be set](https://support.claude.com/en/articles/11176164-use-connectors-to-extend-claude-s-capabilities) to always allow, always ask, or blocked | [An approval step](https://help.zapier.com/hc/en-us/articles/38731463206029-Request-approval-to-keep-your-workflow-running-with-Human-in-the-Loop) you add (1 December 2026) | [An approval step on any AI tool](https://docs.n8n.io/build/integrate-ai/ai-examples/human-in-the-loop-for-tools), which can show the source text if you pass it on |
| **Traced to the words** | If you ask for a quote. Fireflies returns [speakers and times](https://docs.fireflies.ai/mcp-tools/overview) | If you build it | If you build it |
| **Record of approvals, and could it change unnoticed** | Not stated. [Claude's audit log](https://support.claude.com/en/articles/9970975-access-audit-logs) is Enterprise only | Not stated. The pricing page lists [an audit log](https://zapier.com/pricing) | Not stated. [Audit logging on Enterprise](https://n8n.io/pricing/) |
| **Published accuracy** | None for this job: it depends on your prompt | The same | The same |
| **Transcripts** | The meeting tool and the assistant's maker. Anthropic [does not train on business customers' data by default](https://privacy.claude.com/en/articles/7996868-is-my-data-used-for-model-training) (18 August 2026) | Zapier, and each app you connect | Your server if you host it, and any model you call |
| **Changing product** | Easiest of all: swap a server | Easy: swap a step | Easy: swap a step |
| **Cost** | [$20 a seat a month, paid yearly](https://claude.com/pricing), for a team, plus the meeting tool | [From $19.99 a month, paid yearly](https://zapier.com/pricing) | [Free if you host the Community edition](https://docs.n8n.io/deploy/host-n8n/community-edition-features); [from €20 a month](https://n8n.io/pricing/) hosted, paid yearly |
| **Who runs it** | The suppliers, when somebody asks | Zapier | You, or n8n |

**Is CKA just random MCP calls?** An assistant is quicker to start and more flexible. In both, a model judges which
ticket was meant. The difference is what surrounds the model. In CKA, code makes sure every open ticket is checked
against every passage, holds a close until it has the phrase, the number and a person's approval, and stores the
evidence for every change it proposes. In an assistant, that depends on the prompt and on somebody asking. With
"always ask" on, an assistant does get a person's approval. **n8n can enforce fixed rules too**, so against n8n the
honest claim is only that CKA's rules are already written and tested.

## Where the others are better

- **note1:** the quote is on the ticket, it creates tickets, it covers three meeting tools, and it works today.
- **Tactiq:** stricter than CKA about approval, can create and update tickets, and works with four trackers.
- **Jira with Loom:** it can change the status, assignee, priority or description. CKA can only comment and close.
  Jira keeps [a history on each ticket](https://www.atlassian.com/blog/rovo/ai-agents-in-jira?nb=1); when CKA closes
  one, GitHub shows neither the reason nor who approved it.
- **Spinach and Fireflies:** no server of your own to run.
- **Built-in notes:** probably already paid for, and no new supplier for security to review.
- **An assistant:** answers questions nobody planned for.
- **Verbatim:** it works with local models, Slack and three trackers. CKA has no local model or Slack connection, and
  only one tracker. Both are open source and run on your own machine.
- **Zapier and n8n:** connect to far more products. n8n can also run on your own server.

## When not to use CKA

- Your team uses Jira Cloud and can record in Loom. Use Atlassian's.
- You want new tickets made from action items. CKA does not create tickets.
- You need it this month for several people. CKA [can run on one server for an organisation](production-environment.md),
  behind your company sign-in, with a backup script that you schedule yourself. Nobody has done so yet: only automated
  tests have, with a made-up sign-in provider. AI assistants cannot connect to it there.
- You use Teams, Zoom, Jira or Confluence. CKA connects to none of them yet.
- Nobody can look after it. There is no support contract.
- Transcripts may not leave your network. CKA sends them to Anthropic, and has no local model.
- You need meetings deleted on request or after a set time. CKA does neither yet. Unless you change a setting,
  deleting a note makes CKA fetch the meeting again.

## What is not proven

- **Accuracy with real models has not been measured.** We do not know how often CKA picks the wrong ticket.
- **Nothing has run in production**, and no team has used it on its own meetings.
- **Changing product is a design, not a fact**, until a second provider exists for each stage. Only scoring has two.
- **The record can be edited without anyone noticing.** It says who approved what, but cannot prove it.
- **It does not fully explain what CKA left alone.** Below 50% it keeps only a count and the closest ticket.
- **CKA does not check who spoke.** Anyone in the meeting can say the phrase; the person approving is the check.
- **Demand.** This repository has no example of a team that needed this record and lacked it.
- **A connected assistant could be misled** by words said in a meeting into approving a comment, putting one on the wrong
  ticket, or turning down a proposal. It cannot close a ticket.
- **A person may approve without reading.** No test can rule that out.

## What a vendor could copy quickly

These are our judgement, not something a vendor has said.

- **Quickly:** a trigger phrase, a score beside each suggestion, a "suggest only" switch, an approval log. note1 already
  has the switch. An approval log would remove much of CKA's lead over it.
- **Slowly, or not at all:** letting customers read, change and run the whole thing. That is a business choice more than
  a technical one. But CKA's licence also lets anyone copy it, and Verbatim is open already, so it could close the gap from
  the other side.

## What would widen the gap

In the order we would do them:

1. **Publish accuracy**, with the method and the mistakes. We found no figure on the vendor pages we read for
   choosing the right ticket, so this could set CKA apart, if the figure is good.
2. **Put the evidence where people look:** the reason and the approver on the ticket when CKA closes it, a link that others
   can open, and the quote where policy allows it.
3. **Make the record tamper-evident**, so that an edit shows. None of the pages we read describes this.
4. **Prove one change of product:** the same meeting through GitHub and then Jira, with only settings changed.
5. **Offer a local model**, so that a transcript can stay in the building.

If the first three happen, CKA has a clear answer for organisations that are audited, if any want it. If none do,
recommend a product from this page.

## What CKA costs

An estimate from arithmetic. Nothing has been measured. A one-hour meeting is about 9,000 words, which CKA splits into
about 54 passages. Each is sent with every open ticket, and with the title of every closed one. For 100 open tickets
and no closed ones, that is about 1.1 million tokens:

- with Jev, at [$0.042 a million](https://typesafe.ai/pricing), **about 5 cents** (half that until 31 December 2026)
- with Claude Sonnet 5, at [$2 a million in and $10 out](https://claude.com/pricing), **about $2.50 to $3**, plus any
  thinking the model does, which we have not estimated

Twice the open tickets costs about twice as much, and 1,000 closed tickets also roughly double it. Claude also writes
the summary, whichever model does the scoring. That adds a few cents, so with Jev the total is nearly double. Somebody's
time to run CKA will probably cost more than the models.

## Two minutes, to say aloud

> We decide things in meetings, and then the tickets don't change. I built something for that, and I want to be
> straight about where it stands.
>
> You can buy tools for this now, and some are good. If you use Jira and Loom, Atlassian will suggest the ticket
> updates for you. Tactiq finds the tickets you discussed, in four trackers, and will update one if you ask it to and
> then approve. A product called note1 will comment on a GitHub issue with the exact words somebody said. If that's
> all you need, buy one of those.
>
> CKA is for a narrower question: when software changes our records because of something said in a meeting, can we
> show why, and who agreed?
>
> It reads the transcript and scores every open ticket. When it's confident, it leaves a comment. When it's fairly
> sure, it asks a person. Otherwise it leaves the ticket alone. To close a ticket, somebody has to say an agreed
> phrase with the ticket number, and then a person has to approve it. CKA keeps the words, the score, the model and
> the decision.
>
> You could connect an AI assistant to your meetings and your tickets this afternoon, and that's a fair alternative.
> Either way, a model decides which ticket was meant. The difference is that CKA's limits and approvals are in code
> you can read and test, not in a prompt.
>
> Now the honest part. It isn't finished. We haven't measured how often it picks the right ticket. It works with
> Google Meet and GitHub only. And someone with access to the database could change the record without anyone
> noticing.
>
> So I'm not asking you to replace anything. I'd like to know whether "show me why this ticket changed" is a question
> you get asked. If it is, measuring and publishing the accuracy comes first. If it isn't, I'd rather hear that now.

## The five hardest questions

**1. Why not just buy note1 or Tactiq, use Jira with Loom, or run Verbatim?**
For most teams, you should. CKA is worth considering if you need to run the software yourself and keep, for each
proposed change, the words, the score and the decision together. note1 says it has no audit log. We did not find such
a record described for Tactiq or Loom, but we have not tried them. You can run Verbatim
yourself today. It keeps the quote, a confidence level and who confirmed each item, so it is the closest on this point
too. We did not find it recording the model beside each decision, or working on tickets it did not create.

**2. Isn't this a few MCP calls and a prompt?**
You could build something close, and with approval switched on it would be reasonably safe. A model decides which
ticket was meant in both. What you would have to add is what CKA has in code: the same check on every open ticket
every time, no close without the phrase, the number and a person, and stored evidence. In n8n you could build those
too.

**3. How often is it wrong?**
We don't know yet. It has been tested with stand-in models, not measured with real ones. Until it is, set automatic
comments to 0 and connect no assistant, so that a person approves every comment CKA proposes. Tickets it wrongly
ignores would still go unseen.

**4. Does a person approve every change?**
Every close, yes. Every comment, no: by default CKA posts the ones it scores at 90% or above, up to 10 a meeting. One
setting makes all of them wait. An AI assistant connected to CKA can approve comments too, but never a close. A person
can accept all the waiting comments with one click, but closes only one at a time.

**5. Who has asked for this, and could an auditor rely on it?**
*(James: change the first sentence if you know of somebody.)* Nobody that I know of; I am here to find out. And no, an
auditor could not rely on it alone. Anyone who can write to the database
can change the record unnoticed, notes are not encrypted by CKA, and no meeting or note is
deleted automatically. Transcripts go to
Anthropic, to TypeSafe if you choose Jev, and to your AI assistant's supplier if you connect one. It should not hold
sensitive meetings yet.
