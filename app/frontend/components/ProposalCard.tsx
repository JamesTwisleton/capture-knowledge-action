import type { ReactNode } from 'react';
import type { Tickets } from '../lib/use-tickets';
import type { Action, Ticket } from '../lib/api';
import { Age } from './Age';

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
        {action.inTrial ? (
          <span className="badge dim">From a trial: an answer is only recorded</span>
        ) : (
          <span className={`badge ${closes ? 'warn' : 'blue'}`}>{closes ? 'Closes the ticket' : 'Adds a comment'}</span>
        )}
      </div>
      <p className="ticket-title two-lines">
        {ticket ? <TicketTitle ticket={ticket} /> : <span className="muted">{tickets.missing(action.workItemId)}</span>}
      </p>
      {/* All of it, however long. A "show more" would let somebody accept without the words that say no. */}
      <blockquote>{action.excerpt}</blockquote>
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

function why({ type, confidence, threshold, decidedBy }: Action, waited: boolean) {
  const sure = percent.format(confidence);
  if (type === 'CLOSE') {
    return `Somebody said the trigger phrase with this ticket's number, and CKA is ${sure} sure they asked to close it. A person always decides that.`;
  }
  const line = `CKA is ${sure} sure this ticket was discussed. It comments by itself from ${percent.format(threshold)}`;
  if (confidence >= threshold && waited) return `${line}, but it held this one back for a person.`;
  if (confidence < threshold || !decidedBy) return `${line}.`;
  // It was held back like that, or a person linked a passage to this ticket. The back end does not say which.
  return `CKA's score for it was ${sure}.`;
}
