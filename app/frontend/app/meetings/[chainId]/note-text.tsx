import { memo, type ReactNode } from 'react';
import Markdown, { type Components } from 'react-markdown';

/** The note's own headings go below the page's "Note" heading. */
const SHOWN: Components = {
  h1: 'h3',
  h2: 'h4',
  h3: 'h5',
  h4: 'h6',
  h5: 'h6',
  a: ({ href, children }) => <SafeLink href={href}>{children}</SafeLink>,
  // Loading a picture tells its server who is reading, and when.
  img: ({ alt }) => <span className="muted">[Picture not loaded{alt && `: ${alt}`}]</span>,
};

/**
 * A stored note. People and an AI model wrote it, so it is untrusted: react-markdown shows HTML in it as
 * text. Kept between refreshes, because a transcript is long and rarely changes.
 */
export const NoteText = memo(function NoteText({ title, markdown }: { title: string; markdown: string }) {
  const heading = `# ${title}\n`; // The page has it already.
  return (
    <div className="card note">
      <Markdown components={SHOWN}>
        {markdown.startsWith(heading) ? markdown.slice(heading.length) : markdown}
      </Markdown>
    </div>
  );
});

/** A link says which site it opens, because its words can claim another. Any other kind is only words. */
function SafeLink({ href, children }: { href?: string; children: ReactNode }) {
  const url = href && URL.canParse(href) ? new URL(href) : undefined;
  if (url?.protocol !== 'https:' && url?.protocol !== 'http:') return children;
  return (
    <>
      <a href={url.href} target="_blank" rel="noreferrer">
        {children}
      </a>{' '}
      <span className="muted small">({url.host})</span>
    </>
  );
}
