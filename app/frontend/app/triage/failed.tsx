import { Answers, FAILED_AGAIN, type Said } from '../../components/Answers';
import { ProposalCard } from '../../components/ProposalCard';
import type { Action } from '../../lib/api';
import { useKept } from '../../lib/use-kept';
import type { Tickets } from '../../lib/use-tickets';
import { outcome } from './outcome';

export function Failed({
  failed,
  newest,
  tickets,
  refresh,
}: {
  failed: Action[];
  newest?: Action[];
  tickets: Tickets;
  refresh: () => void;
}) {
  const kept = useKept(failed, ({ id }) => id);
  if (!kept.length) return <p className="muted">None.</p>;
  return kept.map(({ thing: action, gone }) => {
    const closes = action.type === 'CLOSE';
    const now = newest?.find(({ id }) => id === action.id);
    const say = (reply: Action): Said =>
      reply.state === 'FAILED'
        ? { text: FAILED_AGAIN, buttons: 'now' }
        : { text: outcome(reply), buttons: reply.state === 'ACCEPTED' ? 'when the list is read' : undefined };
    return (
      <ProposalCard key={action.id} action={action} tickets={tickets}>
        {!gone && <p className="problem">{outcome(action)}</p>}
        <Answers<Action>
          id={action.id}
          thing={action}
          of={`${closes ? 'close' : 'comment on'} ${action.workItemId}${action.meetingTitle ? `, from ${action.meetingTitle}` : ''}`}
          choices={[
            // The back end refuses it for a meeting that was in a trial.
            ...(action.inTrial
              ? []
              : [
                  {
                    ask: 'POST /api/actions/{id}/retry',
                    label: 'Try again',
                    means: closes
                      ? 'closes the ticket, unless somebody has ever reopened it. No AI model is asked.'
                      : 'posts the comment, unless it did arrive the first time. No AI model is asked.',
                  },
                ]),
            {
              ask: 'POST /api/actions/{id}/dismiss',
              label: 'Dismiss',
              look: 'danger',
              means: 'CKA gives this up, and leaves the ticket as it is. This cannot be undone.',
            },
          ]}
          say={say}
          became={
            gone && (now && now.state !== 'FAILED' ? outcome(now) : 'This has been answered. If its result does not show here, check the ticket.')
          }
          refresh={refresh}
        />
      </ProposalCard>
    );
  });
}
