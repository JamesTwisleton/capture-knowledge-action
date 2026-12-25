# Correcting the PRD's claim about the gap (v0.9.12)

**Why.** README section 2 said no vendor supports a mix of suppliers. Vendors' own pages, read on 24 and 25 December 2026,
show several that do. The PRD also offered local AI models as if CKA could use one. It cannot. A colleague who checks either
claim would stop trusting the rest.

**What you decide by merging.** Whether the smaller claim is the one you want to make. It replaces decision 26,
"position against suite lock-in", which was yours. No code changes. It goes on top of
[PR 57](https://github.com/JamesTwisleton/capture-knowledge-action/pull/57).

## Exactly what changes

| Where | It said | It now says | Why |
|---|---|---|---|
| README, warning | Local self-hosted models are a first-class option | CKA cannot use a local model yet, so every transcript leaves your infrastructure | Only Claude is connected |
| README 1 | "without locking you into any single vendor" | Designed so that no single vendor is built in | A design, not yet shown |
| README 1 | CKA "lets you swap any one of them" | Designed to allow it; section 2 says what exists today | Each stage has one provider, except decisions |
| README 2, the pattern | Sold only inside a single vendor's suite | note1, Tactiq, Loom, n8n and Verbatim all work across vendors, with links | Their own pages say so |
| README 2, the observation | Mixing vendors is the gap, and no vendor has an incentive to offer it | It is not a gap. A smaller one is named, with no evidence yet that anybody wants it | As above |
| README 2, what exists | Nobody has combined model gateways with a workflow | CKA uses such a gateway, and concentrates on what to change and why | We cannot show that nobody has |
| README 2, last part | A list of swappable platforms, as the gap CKA fills | What exists today, and what is unproven | Separates plan from fact |
| README 3 and J1 | CKA writes to any store and updates any tracker; any combination "works the same way" | It is designed to. Today: a Markdown vault and GitHub Issues | As above |
| README 3, on MCP | "Any provider can be satisfied by an MCP-conformant server" | An assistant can use CKA through MCP. CKA cannot use an MCP server as a provider yet | Only the first half is built |
| 8.1 and 10, on MCP | A provider "can be" an MCP server | It could be one day; not yet | The same |
| README J2 | Can run with no hosted service beyond the meeting platform | The summary still needs Claude | Only Claude is connected |
| 7.2 | A table of providers, built and not | The same table, and a line saying which are built | |
| 8.1 | Local models are "first-class with no extra work" | A small change, but not built or tested | |
| 12 | Local models are the privacy-safe option | They would be, but CKA cannot use one yet | |
| 14 | The site is built as described; the demo script opens on lock-in | The live site still makes both old claims; the script opens with what exists. The line "including your own" AI waits until it is true | |
| 15 | | Entry 78, which corrects entry 26 | Entry 26 stays, as history |
| Demo script, opening | "every existing solution is tightly bound to one vendor's ecosystem", and of a mix of vendors, "That's entirely possible" | Names two good products, then what CKA adds and what it works with today | You would say this aloud |
| Roadmap, opening (not the PRD) | "It does not act on tickets yet" | It comments on and closes GitHub issues | It has since been built |
| Demo script, six later lines | Teams, Jira, Confluence and any AI model offered as available | Says what works today | The same |

## Not changed, for you to decide

1. **The live site** makes both old claims, in its "problem" section, its privacy warning and the click-through demo.
   *Suggested: correct it next, before you share the link.*
2. **The demo script still says CKA can reassign a ticket or change its status.** It can only comment and close. It also says a provider
   can be an MCP server, which is not built. Those are your words, so neither is changed.
   *Suggested: correct it when you next read the script aloud.*
3. **The principles, most journeys and the 8.1 diagram still describe the full design**, such as Teams with Confluence and Jira. Section 2 now says what
   exists. *Suggested: leave them.*

The version line and the changelog change too.

**The weakest sentence is the smaller claim itself.** One search by a reviewer found Verbatim, which already does much of it.
Another search may find more.

**To check it:** read section 2 aloud, and open the note1 and Loom links.
