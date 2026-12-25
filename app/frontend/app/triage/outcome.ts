import type { Action } from '../../lib/api';

/** What became of an action, in words. Empty while it waits. */
export function outcome({ state, type, error, decidedBy }: Action) {
  const by = decidedBy ? ` by ${decidedBy}` : '';
  switch (state) {
    case 'PENDING':
      return '';
    case 'ACCEPTED':
      return `Accepted${by}. CKA is doing it now.`;
    case 'APPLIED':
      return `${type === 'CLOSE' ? 'Ticket closed' : 'Comment posted'}. ${decidedBy ? `Accepted${by}.` : 'CKA decided this by itself.'}`;
    case 'FAILED':
      return `Failed: ${error}. ${decidedBy ? `Accepted${by}.` : 'CKA decided this by itself.'}`;
    case 'REJECTED':
      return `Rejected${by}. Nothing was done to the ticket.`;
    case 'ACCEPTED_IN_TRIAL':
      return `Accepted${by}. This meeting is part of a trial, so nothing is ever posted.`;
    case 'DISMISSED':
      return 'Failed, then dismissed.';
  }
}
