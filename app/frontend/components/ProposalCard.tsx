import { type ReactNode, useState } from 'react';
import type { Action, Ticket } from '../lib/api';
import { Age } from './Age';

const LONG_PASSAGE = 300;

const percent = new Intl.NumberFormat('en-GB', { style: 'percent', maximumFractionDigits: 1 });

/** One thing CKA proposed or tried, with what a person needs to judge it. `children` is what can be done about it. */
export function ProposalCard({
  action,
  ticket,
  noTicket,
  children,
}: {
  action: Action;
  ticket?: Ticket;
  /** Why there is no title. Always shown in its place, so that a title arriving late moves no button. */
  noTicket: string;
  children: ReactNode;
}) {
  const closes = action.type === 'CLOSE';
  const name = closes ? `Close ticket ${action.workItemId}` : `Comment on ticket ${action.workItemId}`;
  return (
    <article className={`card proposal ${action.type.toLowerCase()}`} aria-label={name}>
      <div className="p-head">
        <h3>{name}</h3>
        <span className={`badge ${closes ? 'warn' : 'blue'}`}>{closes ? 'Closes the ticket' : 'Adds a comment'}</span>
      </div>
      <p>{ticket ? <TicketTitle ticket={ticket} /> : <span className="muted">{noTicket}</span>}</p>
      <Passage text={action.excerpt} />
      <p>{why(action)}</p>
      <p className="p-meta">
        From {action.meetingTitle ? <bdi>{action.meetingTitle}</bdi> : 'a meeting CKA could not record'}. Suggested by{' '}
        {action.provider}, {action.model}, <Age at={action.createdAt} />.
      </p>
      {children}
    </article>
  );
}

export function TicketTitle({ ticket: { title, url } }: { ticket: Ticket }) {
  // Another scheme could run code, and the address is the ticket system's word.
  if (!url.startsWith('https://')) return <bdi>{title}</bdi>;
  return (
    <a href={url} target="_blank" rel="noreferrer">
      <bdi>{title}</bdi>
    </a>
  );
}

function Passage({ text }: { text: string }) {
  const [all, setAll] = useState(false);
  const long = text.length > LONG_PASSAGE;
  return (
    <blockquote>
      {long && !all ? `${text.slice(0, LONG_PASSAGE)}…` : text}
      {long && (
        <button className="btn" onClick={() => setAll(!all)} aria-expanded={all}>
          {all ? 'Show less' : 'Show more'}
        </button>
      )}
    </blockquote>
  );
}

function why({ type, state, confidence, threshold, decidedBy }: Action) {
  const sure = percent.format(confidence);
  if (type === 'CLOSE') {
    return `Somebody said the trigger phrase with this ticket's number, and CKA is ${sure} sure they asked to close it. A person always decides that.`;
  }
  const line = `CKA is ${sure} sure this ticket was discussed. It comments by itself from ${percent.format(threshold)}`;
  if (confidence < threshold || !(decidedBy || state === 'PENDING')) return `${line}.`;
  if (state === 'PENDING') return `${line}, but this meeting had used up its automatic comments.`;
  // Either that, or a person linked a passage to this ticket. The back end does not say which.
  return `CKA's score for it was ${sure}.`;
}
