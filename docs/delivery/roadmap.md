# Roadmap

## What CKA is for

A business has meetings in one vendor's product, documents in another's and tickets in a third's,
and little joining them across vendors. CKA is being built to join them, on the business's own
infrastructure, with any one of the three replaceable. **Today** it captures from Google Meet and
writes notes; it does not act on tickets yet.

### Checked against what exists (22 December 2026)

One round of web searches, mostly vendor pages, so a read and not a study.

| Already available | Where | So CKA should not claim it |
|---|---|---|
| Drafting Confluence pages and Jira items from a recording, when asked | [Atlassian](https://www.atlassian.com/blog/company-news/team26-europe-teamwork-collection) (Loom with Rovo) | "Recording to tickets" by itself |
| Suggesting updates to existing Jira items from a meeting transcript, accepted by a person | [Atlassian](https://support.atlassian.com/jira-software-cloud/docs/get-ai-suggested-work-item-updates-from-loom-meetings-in-jira/) (Loom with Rovo) | "Acts on the tickets you already have" by itself |
| Building a workflow by describing it, over MCP | [n8n](https://n8n.io/mcp/) | "Set it up by asking" by itself |
| An approval step inside an automation | [Zapier](https://zapier.com/mcp/human-in-the-loop) | "Human in the loop" by itself |
| Self-hosted transcription with an MCP server | [Vexa](https://github.com/Vexa-ai/vexa) | Transcription |
| Reviewing drafted tickets in a chat | [Tactiq's guide](https://tactiq.io/learn/jira-mcp-how-to-connect-claude-and-turn-meetings-into-jira-tickets) | One-off use by one person |

We found no product doing all four together. One round of searching cannot show that none exists.

1. **Runs unattended across vendors, on your own servers.** Nobody has to ask. Transcripts
   still go to whichever LLM and decision provider you configure, unless those are local.
2. **Acts on the tickets you already have, whichever vendor holds them.** Atlassian does this
   between its own products.
3. **One record from the spoken sentence to the ticket change**, with who or what decided.
4. **Learns where to set its own caution** from the team's decisions, and only ever suggests.

Point 4 and the quality of point 2 are claims until measured: see [`evals.md`](evals.md).

If a ticket does not serve one of those, or quick setup, question it.

## Order of work

| Wave | Tickets | Why now | Needs from a person |
|---|---|---|---|
| 0 | T09 ([PR 41](https://github.com/JamesTwisleton/capture-knowledge-action/pull/41)) | Everything stacks on it | Merge |
| 1 | T08, T13, in parallel | The decision layer and somewhere for it to act | Briefs; a GitHub token; optionally a Jev key |
| 2 | T08 second pass, T26 PRs 1 and 2, T30 part 1, T15 | Real scoring, sign-in and pipeline IDs, then the API over them | Brief |
| 3 | T23, T16 | Calibration, then the screens that show it | Brief; a look at the screens |
| 4 | T17, T19 | Failure handling, then seed and reset (the recording waits for T22) | Brief |
| 5 | T18, T22, T20 | MCP over the finished API, meeting script, setup | Read the script aloud on a Meet call |
| 6 | T21 | The recording | Record it |
| 7 | The rest of T24 to T31, below | Production-ready, not locked in, and proven in an organisation | Brief each; permission for the trial |

## After the MVP

The MVP has one provider per stage, so it cannot *prove* there is no lock-in, and it assumes a
trusted laptop. These close that gap. Not filed as issues yet.

- **T24. A second provider per stage.** Confluence for knowledge, Jira for work items, and a second
  capture source. *Done when* the same recording runs through both stacks with only configuration
  changed, and one shared contract test suite passes for every implementation of an interface.
- **T25. Set up by asking.** "Put my Google Meet recordings into Confluence and suggest ticket
  actions", said to any MCP client, produces a working pipeline. Needs configuration that changes at
  runtime rather than through `.env`. The assistant proposes a configuration and a person approves
  it; credentials are entered in CKA's own page and never pass through the assistant. The same
  operations sit behind a setup screen. *Depends on* T18, T24, T26 and T30 part 1, except its first PR, which comes before T24.
- **T26. Access and secrets.** Single sign-on (OIDC), roles (who may approve, who may configure), authentication
  for MCP, credentials encrypted or held in a secrets manager. The audit trail then names real
  people. *Done when* an anonymous caller can do
  nothing but read the health check.
- **T27. Safe to operate.** Durable queues, so an event in flight survives a restart (today it does
  not); a production image; backup and restore; metrics; spend limits; dependency and
  image scanning; one tested cloud deployment.
- **T30. Several pipelines.** One CKA serves several routes, each with its own providers, trigger
  phrase, lines and history. With one route, the word "pipeline" appears nowhere. **Part 1, before
  T15:** every event and stored row carries a pipeline ID. **Part 2, with T25:** each pipeline
  chooses its own providers. See the [brief](briefs/T30.md). *Done when* two routes run at once
  without seeing each other's tickets, and a test proves a single route shows no trace of the idea.
- **T31. Automatic closing.** A switch, off by default, that lets CKA close a ticket without asking.
  Only an administrator can turn it on, on CKA's own page and never through an assistant. The trigger
  phrase, the ticket ID and the 90% line still all apply. It replaces T08's fixed rule with a stored
  setting per pipeline. *Done when* the safety cases run with it on
  as well as off, and turning it on or off is in the audit trail. *Depends on* T15, T26, T08's evals.
- **T28. Shadow trial.** Adds a mode in which CKA proposes everything and posts nothing, then runs it
  on an organisation's real meetings. For a random sample, someone who attended lists the tickets
  discussed *before* seeing CKA's proposals, because accepting and rejecting cannot show what was
  missed. *Depends on* T26, T27, T29, and T24 if the organisation does not use Meet and GitHub.
- **T29. Data protection.** How long transcripts, notes and audit entries are kept; erasing one
  meeting everywhere, CKA's comments included; which provider receives which fields; a local-model
  option tested end to end. *Done when* one meeting can be erased and a report proves it.
