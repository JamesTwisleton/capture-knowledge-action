# `meetings/[chainId]/` — one meeting: its note, and what CKA did

`page.tsx` asks for both, and either can fail without the other. `history.tsx` shows each audit step in the back
end's own words, so a new kind of step needs nothing here.

**`note-text.tsx` holds what makes a note safe to show.** People and an AI model wrote it.

- **Give `react-markdown` no plugin that allows HTML.**
- **Only the summary is Markdown.** The transcript and the platform's own summary are plain text, and Markdown
  would lose or join their words. They start at headings that `MarkdownVaultKnowledgeProvider` writes: change those
  in both places.
- **Links go through `SafeLink`**, which allows `http://` and `https://` and says which site each one opens.
- **No picture is loaded.** Asking for one tells its server who is reading, and when.
