# CKA and what you could use instead

For James, before presenting CKA. **Every vendor page linked here was read on 24 December 2026.** Where a page shows
its own date, the date is given. "Not stated" means the linked pages do not say. No product was tried. CKA is described
as built on the branch this page starts from (`fd01b13a`).

## The answer

**The gap is small, and it is not the idea.** Matching what a meeting said to the tickets a team already has is on sale:

- [note1](https://note1.ai/integrations/github) finds the matching GitHub issue and comments on it with the speaker's
  words and a link to the meeting. If unsure, it asks a person.
- [Jira with Loom](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/)
  suggests changes to existing tickets after a meeting, and a person accepts or discards each one (page dated
  20 April 2026).

**What CKA has that we did not find stated for either** is a combination: code you run and can change, a record of why
each change was proposed and who approved it, and a rule that a ticket is closed only after somebody says an agreed
phrase with its number and a person then approves.

That matters to an organisation that must answer "why did this ticket change?" and wants to run the software itself.
For most other teams, buying is the better choice today. CKA is not finished: no model's accuracy has been measured in
it, it has never run in production, and much of what is described here waits in unmerged pull requests.

## The nearest two

| | CKA | note1 | Jira with Loom and Rovo |
|---|---|---|---|
| **Does a person approve first?** | **Closing: always. Comments: not always.** At 90% or above, up to 10 a meeting post by themselves; set the limit to 0 and all wait. Below 90%, a person decides | [Your choice](https://note1.ai/integrations/github): suggest every match, or link strong ones automatically. New issues are created automatically unless you turn that off | [Yes](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/), for each suggestion, or "Accept all" |
| **Can a comment be traced to the words?** | In CKA, yes: the passage, score, model and decision are kept. **On the ticket, only partly:** it names the meeting and a note's file path, which others cannot open. Quoting is off by default | [Yes, on the ticket](https://note1.ai/integrations/github): quote, speaker and a link to the meeting | Not stated. Suggestions come from the transcript |
| **Tamper-evident record?** | **No.** Anyone who can write to the database file can change it | [No audit log at all](https://note1.ai/help/security-privacy-data) (24 December 2026) | [An organisation audit log exists](https://support.atlassian.com/security-and-access-policies/docs/track-organization-activities-from-the-audit-log/). Tamper evidence: not stated |
| **Published accuracy?** | **None. Not measured yet** | Not stated | No figure. Atlassian says [quality may vary](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/) |
| **Where do transcripts go?** | Google, your machine, Anthropic, and TypeSafe if you choose Jev. There is no local model | note1, and [up to eight AI suppliers](https://note1.ai/help/security-privacy-data). You cannot choose the region | Atlassian, and [outside model suppliers that it says do not store it](https://www.atlassian.com/trust/ai) |
| **Changing product** | Designed for it, **not proven**: one meeting source, one note store, one tracker, one LLM supplier. Notes are Markdown files you keep | Works with [Meet, Teams and Zoom, and eight task tools](https://note1.ai/help/connect-slack-and-task-tools). [No whole-workspace export](https://note1.ai/help/security-privacy-data) | Loom records [Meet, Teams and Zoom](https://support.atlassian.com/loom/docs/set-up-automated-meeting-recording/). The tickets must be in Jira Cloud |
| **Cost** | No licence fee. You pay for models, a machine and somebody's time ([estimate](#what-cka-costs)) | [$16 a seat a month, or $12 paid yearly](https://note1.ai/pricing) (Pro) | [Jira Standard, listed at $8.48](https://www.atlassian.com/software/jira/pricing), plus [Loom Business + AI, listed at $24](https://www.atlassian.com/software/loom/pricing), per user per month |
| **Who runs it?** | You. Today that means one computer | note1 | Atlassian |

## Other meeting-notes products

Chosen because their own pages describe work with tickets.

| | Spinach | Fireflies |
|---|---|---|
| **Approval** | [Nothing reaches Jira until you click](https://www.spinach.ai/blog/automatically-create-jira-tickets-from-zoom-meeting-notes) to create the ticket (22 December 2026) | [Creates Jira issues automatically](https://guide.fireflies.ai/articles/6214483081-how-to-integrate-jira-with-fireflies). You can also [pick tasks to send by hand](https://guide.fireflies.ai/articles/1746282244-manually-send-fireflies-tasks-to-project-management-tools) |
| **Existing tickets** | [Tags the Jira tickets mentioned](https://www.spinach.ai/integrations/jira). Does the same for Linear; GitHub is not stated | Not stated in the Jira guide, which only describes creating issues |
| **Traced to the words** | Not stated | [Meeting details, times and links go in the issue](https://fireflies.ai/integrations/project-management/jira) |
| **Tamper-evident record** | Not stated | [Audit logs on Enterprise](https://fireflies.ai/pricing). Tamper evidence: not stated |
| **Published accuracy** | No figure for picking the right ticket on these pages | The same |
| **Transcripts** | Spinach, on [Amazon's cloud](https://www.spinach.ai/security) | Fireflies. It says it and its suppliers [do not train on them](https://fireflies.ai/security). Private storage on Enterprise |
| **Changing product** | Links to [six project tools](https://www.spinach.ai/pricing) | Links to [many tools](https://fireflies.ai/integrations), and offers an API |
| **Cost** | [$2.90 a meeting hour, or $19 a user a month](https://www.spinach.ai/pricing) | [$18 a seat a month, or $10 paid yearly](https://fireflies.ai/pricing) (Pro) |
| **Who runs it** | Spinach | Fireflies |

## Notes built into the meeting tool

You may already pay for one of these. CKA itself reads the notes Google Meet makes, so it is an addition to Meet's, not
a replacement.

| | Google Meet | Microsoft Teams | Zoom |
|---|---|---|---|
| **What happens to actions** | [Can be added to Google Tasks](https://support.google.com/meet/answer/18481437?hl=en). Jira and GitHub: not stated | [Sent to Planner](https://support.microsoft.com/en-us/teams/copilot/facilitator-in-microsoft-teams-meetings). Jira and GitHub: not stated | ZoomMate [connects to Jira and runs workflows](https://www.zoom.com/en/products/ai-assistant/). What it changes in a ticket: not stated |
| **Approval** | You turn the step on; it can then run for every meeting in a series | You choose "Accept to sync". Tasks you ask for in the chat sync at once | It offers approval workflows. For a Jira change: not stated |
| **Traced to the words** | Not stated for a task | Not stated for a task | Not stated |
| **Tamper-evident record** | Not stated | Not stated | Not stated |
| **Published accuracy** | No figure. Google says a summary [can be incomplete or wrong](https://support.google.com/meet/answer/14754931) | Not stated | Not stated |
| **Transcripts** | [Stay within your organisation's Workspace](https://knowledge.workspace.google.com/admin/generative-ai/generative-ai-in-google-workspace-privacy-hub), says Google | [Microsoft 365, under its existing commitments](https://learn.microsoft.com/en-us/copilot/plan/microsoft-365-copilot-privacy) | Zoom |
| **Changing product** | Notes are Google Docs | Notes are Loop pages | Not stated |
| **Cost** | Part of [some Workspace plans](https://support.google.com/meet/answer/14754931); [Standard is £11.80](https://workspace.google.com/pricing?hl=en_uk) a user a month | Needs a Copilot licence: [$18 a user a month, usually $21](https://www.microsoft.com/en-us/copilot/pricing/business), paid yearly, for businesses | [$20 a user a month, or $16.67 paid yearly](https://zoom.us/pricing/aic) |
| **Who runs it** | Google | Microsoft | Zoom |

## Building it from parts

| | An assistant with MCP servers | Zapier | n8n |
|---|---|---|---|
| **Example** | Claude with [Zoom's](https://developers.zoom.us/docs/mcp/zoom/) or [Fireflies'](https://docs.fireflies.ai/mcp-tools/overview) server, and [GitHub's](https://github.com/github/github-mcp-server) or [Atlassian's](https://support.atlassian.com/atlassian-ai-gateway/docs/get-started-with-the-atlassian-remote-mcp-server/) | [A new Fireflies meeting](https://zapier.com/apps/fireflies/integrations/github) starts a flow that [comments on a GitHub issue](https://zapier.com/apps/github/integrations) | The same, with an AI step and the [GitHub step](https://docs.n8n.io/integrations/builtin/app-nodes/n8n-nodes-base.github) |
| **Approval** | [Each tool can be set](https://support.claude.com/en/articles/11176164-use-connectors-to-extend-claude-s-capabilities) to always allow, always ask, or blocked | [An approval step](https://help.zapier.com/hc/en-us/articles/38731463206029-Request-approval-to-keep-your-workflow-running-with-Human-in-the-Loop) you add (1 December 2026) | [An approval step on any AI tool](https://docs.n8n.io/build/integrate-ai/ai-examples/human-in-the-loop-for-tools), which can show the source text if you pass it on |
| **Traced to the words** | If you ask for a quote. Fireflies returns [speakers and times](https://docs.fireflies.ai/mcp-tools/overview) | If you build it | If you build it |
| **Tamper-evident record** | Not stated. [Claude's audit log](https://support.claude.com/en/articles/9970975-access-audit-logs) is Enterprise only | Not stated. The pricing page lists [an audit log](https://zapier.com/pricing) | Not stated. [Audit logging on Enterprise](https://n8n.io/pricing/) |
| **Published accuracy** | None for this job: it depends on your prompt | The same | The same |
| **Transcripts** | The meeting tool and the assistant's maker. Anthropic [does not train on business customers' data by default](https://privacy.claude.com/en/articles/7996868-is-my-data-used-for-model-training) (18 August 2026) | Zapier, and each app you connect | Your server if you host it, and any model you call |
| **Changing product** | Easiest of all: swap a server | Easy: swap a step | Easy: swap a step |
| **Cost** | [$20 a seat a month, paid yearly](https://claude.com/pricing), for a team, plus the meeting tool | [From $19.99 a month, paid yearly](https://zapier.com/pricing) | [Free if you host the Community edition](https://docs.n8n.io/deploy/host-n8n/community-edition-features); [from €20 a month](https://n8n.io/pricing/) hosted, paid yearly |
| **Who runs it** | The suppliers, when somebody asks | Zapier | You, or n8n |

**Is CKA just random MCP calls?** An assistant is quicker to start and more flexible. The difference is where the rules
live. In CKA they are in code: every open ticket is scored against every passage, closing needs the phrase and the
ticket's number, and the evidence is stored each time. In an assistant, the prompt and the person asking decide that.
With "always ask" on, an assistant also gets a person's approval. **n8n can enforce fixed rules too**, so against n8n the
honest claim is only that CKA's rules are already written and tested.

## Where the others are better

- **note1:** the quote is on the ticket, it creates tickets, it covers three meeting tools and eight task tools, and it works today.
- **Jira with Loom:** it can change the status, assignee, priority or description. CKA can only comment and close.
- **Spinach and Fireflies:** ready in minutes, with nothing to run.
- **Built-in notes:** probably already paid for, and no new supplier for security to review.
- **An assistant:** answers questions nobody planned for.
- **Zapier and n8n:** connect to far more products. n8n can also run on your own server.

## When not to use CKA

- Your team uses Jira Cloud and can record in Loom. Use Atlassian's.
- You want new tickets made from action items. CKA does not create tickets.
- You need it this month, for several people, or on a server. CKA runs on one computer.
- You use Teams, Zoom, Jira or Confluence. CKA connects to none of them yet.
- Nobody can look after it. There is no support contract.
- Transcripts may not leave your network. CKA sends them to Anthropic, and has no local model.
- You need meetings deleted on request or after a set time. CKA does neither yet.

## What is not proven

- **Accuracy with real models has not been measured.** We do not know how often CKA picks the wrong ticket.
- **Nothing has run in production**, and no team has used it on its own meetings.
- **Changing product is a design, not a fact**, until a second provider exists for each stage.
- **The record can be edited.** It shows who approved what, but does not prove that nobody changed it.
- **A person may approve without reading.** No test can rule that out.

## What a vendor could copy quickly

These are our judgement, not something a vendor has said.

- **Quickly:** a trigger phrase, a score beside each suggestion, a "suggest only" switch, an approval log. note1 already
  has the switch. An approval log would remove much of CKA's lead over it.
- **Slowly, or not at all:** letting customers read, change and run the whole thing. That is a business choice more than
  a technical one. But CKA's licence also lets anyone copy it.

## What would widen the gap

In the order we would do them:

1. **Publish accuracy**, with the method and the mistakes. We found no vendor above giving a figure for choosing the right
   ticket, so this could set CKA apart, if the figure is good.
2. **Make the record tamper-evident**, so that an edit shows. No page above describes this.
3. **Put the evidence where people look:** a link that others can open, and the quote where policy allows it.
4. **Prove one change of product:** the same meeting through GitHub and then Jira, with only settings changed.
5. **Offer a local model**, so that a transcript can stay in the building.

If only the first two happen, CKA has a clear answer for organisations that are audited. If none do, recommend a product
from this page.

## What CKA costs

An estimate from arithmetic. Nothing has been measured. A one-hour meeting is about 9,000 words, which CKA splits into
about 54 passages. Each is sent with every open ticket, at roughly 170 tokens a ticket. For 100 open tickets that is about
0.9 million tokens:

- with Jev, at [$0.042 a million](https://typesafe.ai/pricing), **about 4 cents**
- with Claude Sonnet 5, at [$2 a million in and $10 out](https://claude.com/pricing), **about $2 to $3**

Twice the open tickets costs about twice as much. The summary adds a few cents. Somebody's time to run CKA will cost more
than either.

## Two minutes, to say aloud

> Every team has this problem. We decide things in a meeting, and the tickets don't change.
>
> You can buy tools for this now, and some are good. If you use Jira and Loom, Atlassian will suggest the ticket updates
> for you. A product called note1 will comment on a GitHub issue with the exact words somebody said. If that's all you
> need, buy one of those.
>
> CKA is for a narrower question: when software changes our records because of something said in a meeting, can we show
> why, and who agreed?
>
> It reads the transcript and scores every open ticket. When it's confident, it leaves a comment. When it's less sure, it
> asks a person. To close a ticket, somebody has to say an agreed phrase with the ticket number, and then a person has to
> approve it. It keeps the words, the score, the model and the name of whoever approved.
>
> You could connect an AI assistant to your meetings and your tickets this afternoon, and that's a fair alternative. The
> difference is that CKA's rules are in code you can read and test, not in a prompt.
>
> Now the honest part. It isn't finished. We haven't measured how often it picks the right ticket. It works with Google
> Meet and GitHub only. The record shows who approved what, but someone with access to the database could still change it.
>
> So I'm not asking you to replace anything. I'd like to know whether "show me why this ticket changed" is a question you
> get asked. If it is, the next steps are to publish the accuracy and to make that record tamper-evident.

## The five hardest questions

**1. Why not just buy note1, or use Jira with Loom?**
For most teams, you should. CKA is worth considering if you need to run the software yourself and keep a record of why each
change was proposed and who approved it. note1 says it has no audit log. We did not find that record described for Atlassian's
feature, but we have not tried it.

**2. Isn't this a few MCP calls and a prompt?**
You could build something close, and with approval switched on it would be reasonably safe. What you would still have to add
is what CKA already has: the same check on every ticket every time, a rule for closing that no prompt can talk its way
round, and stored evidence. In n8n you could build those too.

**3. How often is it wrong?**
We don't know yet. It has been tested with stand-in models, not measured with real ones. Until it is, set automatic comments
to 0, so that a person approves everything.

**4. Does a person approve every change?**
Every close, yes. Every comment, no: by default CKA posts the ones it scores at 90% or above, up to 10 a meeting. One
setting makes all of them wait.

**5. Could an auditor rely on the record, and is our data safe?**
Not on its own. The record can be edited by anyone who can write to the database, notes are not encrypted by CKA, and
nothing is deleted automatically. Transcripts go to Anthropic, and to TypeSafe if you choose Jev. It should not hold
sensitive meetings yet.
