'use client';

import { ProposalCard } from '../../components/ProposalCard';
import { Section } from '../../components/Section';
import { type Action, type Trust, usePolled } from '../../lib/api';
import { History } from './history';
import { outcome } from './outcome';
import { TrackRecord } from './track-record';
import { useTickets } from './use-tickets';
import { Waiting } from './waiting';

export default function TriagePage() {
  // By state, because the plain list is the newest 100, and an old one may still wait behind those.
  const waiting = usePolled<Action[]>('/api/actions?state=PENDING&limit=1000');
  const failed = usePolled<Action[]>('/api/actions?state=FAILED');
  const newest = usePolled<Action[]>('/api/actions');
  const trust = usePolled<Trust[]>('/api/trust');
  const tickets = useTickets([...(waiting.data ?? []), ...(failed.data ?? [])].map((action) => action.workItemId));
  const refresh = () => [waiting, failed, newest].forEach((list) => list.refresh());

  return (
    <>
      <h1>Triage</h1>
      <p className="lede">What CKA wants to do to a ticket and needs an answer for, and what became of the rest.</p>

      <Section title="Waiting for you" polled={waiting}>
        {(actions) => (
          <Waiting waiting={actions} newest={newest.data} tickets={tickets} refresh={refresh} />
        )}
      </Section>

      <Section title="Failed" polled={failed}>
        {(actions) =>
          actions.length ? (
            actions.map((action) => (
              <ProposalCard
                key={action.id}
                action={action}
                ticket={tickets.find(action.workItemId)}
                noTicket={tickets.missing}
              >
                <p className="problem">{outcome(action)}</p>
              </ProposalCard>
            ))
          ) : (
            <p className="muted">None.</p>
          )
        }
      </Section>

      <Section title="Closing tickets: how often people agreed" polled={trust}>
        {(records) => <TrackRecord records={records} />}
      </Section>

      <Section title="Done and rejected" polled={newest}>
        {(actions) => <History actions={actions} tickets={tickets} />}
      </Section>
    </>
  );
}
