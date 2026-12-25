import type { Nodes, Root } from 'mdast';
import { memo, type ReactNode } from 'react';
import Markdown, { type Components } from 'react-markdown';
import { forwards } from '../../../lib/api';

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

/** CKA's own headings over what was said and what the meeting platform wrote. Neither is Markdown. */
const PLAIN_TEXT = /^# (The platform's own summary|Transcript)[ \t]*$/m;

/**
 * A stored note. People and an AI model wrote it, so it is untrusted: react-markdown shows HTML in it as
 * text. Kept between refreshes, because a transcript is long and rarely changes.
 */
export const NoteText = memo(function NoteText({ title, markdown }: { title: string; markdown: string }) {
  const heading = `# ${title}\n`; // The page has it already.
  const note = markdown.startsWith(heading) ? markdown.slice(heading.length) : markdown;
  // [the summary, a heading, its text, a heading, its text]
  const [summary, ...plain] = note.split(PLAIN_TEXT);
  return (
    <div className="card note">
      <Markdown components={SHOWN} remarkPlugins={[asWritten]}>
        {summary}
      </Markdown>
      {plain.map(
        (name, i) =>
          i % 2 === 0 && (
            <details key={i}>
              <summary>{name}</summary>
              <p className="plain">{plain[i + 1].trim()}</p>
            </details>
          ),
      )}
    </div>
  );
});

/** A link says which site it opens, because its words can claim another. Any other kind is only words. */
function SafeLink({ href, children }: { href?: string; children?: ReactNode }) {
  const url = href && URL.canParse(href) ? new URL(href) : undefined;
  if (url?.protocol !== 'https:' && url?.protocol !== 'http:') {
    return (
      <>
        {children}
        {href && ` (${href})`}
      </>
    );
  }
  return (
    <>
      <a href={url.href} target="_blank" rel="noreferrer">
        {children ?? 'link'}
      </a>{' '}
      <span className="muted small">({url.host})</span>
    </>
  );
}

const DEEPEST = 50;

/** Four places where Markdown would not show what the summary says. */
function asWritten() {
  return (summary: Root, file: { toString(): string }) => {
    const source = file.toString();
    const written = ({ position }: Nodes) => source.slice(position?.start.offset, position?.end.offset);
    const waiting: { parent: Nodes; depth: number }[] = [{ parent: summary, depth: 0 }];
    for (let next = waiting.pop(); next; next = waiting.pop()) {
      const { parent, depth } = next;
      if (!('children' in parent)) continue;
      // "[142]: closed" is where a link leads, to Markdown, and would not be shown.
      const children = (parent.children as Nodes[]).map((child): Nodes =>
        child.type === 'definition' ? { ...child, type: 'paragraph', children: [{ type: 'text', value: written(child) }] } : child,
      );
      parent.children = children as typeof parent.children;
      if (depth === DEEPEST) {
        // Thousands of quotes inside each other crash the browser.
        parent.children = [{ type: 'text', value: children.map(written).join('\n') }];
        continue;
      }
      for (const child of children) {
        // "&#x202e;" shows the words after it backwards, which could hide where a link goes.
        if (child.type === 'text') child.value = forwards(child.value);
        if ('alt' in child) child.alt = forwards(child.alt ?? '');
        if ('label' in child) child.label = forwards(child.label ?? '');
        // "142." then "149." are tickets, and Markdown would count on from the first: 142, 143.
        if (parent.type === 'list' && parent.ordered) child.data = { hProperties: { value: `${parseInt(written(child))}` } };
        waiting.push({ parent: child, depth: depth + 1 });
      }
    }
  };
}
