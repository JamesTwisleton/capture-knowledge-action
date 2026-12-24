import type { Nodes, Root } from 'mdast';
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
      <Markdown components={SHOWN} remarkPlugins={[keepWords]}>
        {markdown.startsWith(heading) ? markdown.slice(heading.length) : markdown}
      </Markdown>
    </div>
  );
});

/** A link says which site it opens, because its words can claim another. Any other kind is only words. */
function SafeLink({ href, children }: { href?: string; children?: ReactNode }) {
  const url = href && URL.canParse(href) ? new URL(href) : undefined;
  if (url?.protocol !== 'https:' && url?.protocol !== 'http:') return children;
  return (
    <>
      <a href={url.href} target="_blank" rel="noreferrer">
        {children ?? 'link'}
      </a>{' '}
      {/* bdi, or a hidden character in the note could show the site's name backwards. */}
      <bdi className="muted small">({url.host})</bdi>
    </>
  );
}

const DEEPEST = 50;

/** Undoes what Markdown does to words that were spoken, not written as Markdown. */
function keepWords() {
  return (note: Root, file: { toString(): string }) => {
    const asWritten = ({ position }: Nodes): Nodes => ({
      type: 'text',
      value: file.toString().slice(position?.start.offset, position?.end.offset),
    });
    const waiting: { parent: Nodes; depth: number }[] = [{ parent: note, depth: 0 }];
    for (let next = waiting.pop(); next; next = waiting.pop()) {
      const { parent, depth } = next;
      if (!('children' in parent)) continue;
      parent.children = (parent.children as Nodes[]).flatMap((node): Nodes[] => {
        // "[Tom]: yes" is where a link leads, to Markdown, and would not be shown.
        if (node.type === 'definition') return [{ type: 'paragraph', children: [asWritten(node)] } as Nodes];
        // Thousands of quotes inside each other crash the browser.
        if (depth === DEEPEST && 'children' in node) return [asWritten(node)];
        // A transcript has a line for each thing said, which would run together.
        if (node.type === 'text') {
          return node.value.split('\n').flatMap((line, i): Nodes[] => {
            const text: Nodes = { type: 'text', value: line };
            return i ? [{ type: 'break' }, text] : [text];
          });
        }
        waiting.push({ parent: node, depth: depth + 1 });
        return [node];
      }) as typeof parent.children;
    }
  };
}
