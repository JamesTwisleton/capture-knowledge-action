import { type ReactNode, useRef, useState } from 'react';
import type { Tickets } from '../lib/use-tickets';
import type { Action, Ticket } from '../lib/api';
import { Age } from './Age';

const LONG_PASSAGE = 600;
const SHOWN = 300;

export const percent = new Intl.NumberFormat('en-GB', { style: 'percent', maximumFractionDigits: 1 });

/** One thing CKA proposed or tried, with what a person needs to judge it. `children` is what can be done about it. */
export function ProposalCard({
  action,
  tickets,
  waited = false,
  children,
}: {
  action: Action;
  tickets: Tickets;
  /** It waited for a person, whatever has become of it since. */
  waited?: boolean;
  children: ReactNode;
}) {
  const ticket = tickets.find(action.workItemId);
  const closes = action.type === 'CLOSE';
  const name = closes ? `Close ticket ${action.workItemId}` : `Comment on ticket ${action.workItemId}`;
  return (
    <article className={`card proposal ${action.type.toLowerCase()}`} aria-label={name}>
      <div className="p-head">
        <h3>{name}</h3>
        <span className={`badge ${closes ? 'warn' : 'blue'}`}>{closes ? 'Closes the ticket' : 'Adds a comment'}</span>
      </div>
      <p className="ticket-title two-lines">
        {ticket ? <TicketTitle ticket={ticket} /> : <span className="muted">{tickets.missing(action.workItemId)}</span>}
      </p>
      <Passage text={action.excerpt} of={name} />
      <p>{why(action, waited)}</p>
      <p className="p-meta">
        From {action.meetingTitle ?? 'a meeting CKA could not record'}. Suggested by {action.provider}, {action.model}.
        {/* On its own line, or "1 minute ago" could wrap where "just now" did not, and move the buttons. */}
        <br />
        Found <Age at={action.createdAt} />.
      </p>
      {children}
    </article>
  );
}

export function TicketTitle({ ticket: { title, url } }: { ticket: Ticket }) {
  // Another scheme could run code, and the address is the ticket system's word.
  if (!url?.startsWith('https://')) return title;
  return (
    <a href={url} target="_blank" rel="noreferrer">
      {title}
    </a>
  );
}

/** @param of names its card for a screen reader, which meets the button without it */
export function Passage({ text, of }: { text: string; of: string }) {
  const quote = useRef<HTMLQuoteElement>(null);
  const [all, setAll] = useState(false);
  const short = !all && text.length > LONG_PASSAGE;
  return (
    <blockquote ref={quote} tabIndex={-1}>
      {short ? `${text.slice(0, SHOWN)}…` : text}
      {/* No "Show less": it would pull the buttons below up, under a finger that taps twice. */}
      {short && (
        <button
          className="btn"
          onClick={() => {
            quote.current?.focus({ preventScroll: true }); // The button goes, and would take the keyboard's place with it.
            setAll(true);
          }}
          aria-label={`Show more: ${of}`}
        >
          Show more
        </button>
      )}
    </blockquote>
  );
}

function why({ type, confidence, threshold, decidedBy }: Action, waited: boolean) {
  const sure = percent.format(confidence);
  if (type === 'CLOSE') {
    return `Somebody said the trigger phrase with this ticket's number, and CKA is ${sure} sure they asked to close it. A person always decides that.`;
  }
  const line = `CKA is ${sure} sure this ticket was discussed. It comments by itself from ${percent.format(threshold)}`;
  if (confidence >= threshold && waited) return `${line}, but this meeting had used up its automatic comments.`;
  if (confidence < threshold || !decidedBy) return `${line}.`;
  // It was held back like that, or a person linked a passage to this ticket. The back end does not say which.
  return `CKA's score for it was ${sure}.`;
}
