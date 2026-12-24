'use client';

import { ProposalCard } from '../../components/ProposalCard';
import { Section } from '../../components/Section';
import { type Action, type Trust, usePolled } from '../../lib/api';
import { History } from './history';
import { outcome } from './outcome';
import { TrackRecord } from './track-record';
import { useTickets } from '../../lib/use-tickets';
import { Waiting } from './waiting';

export default function TriagePage() {
  // By state, because the plain list is the newest 100, and an old one may still wait behind those.
  const waiting = usePolled<Action[]>('/api/actions?state=PENDING&limit=1000');
  const failed = usePolled<Action[]>('/api/actions?state=FAILED');
  const newest = usePolled<Action[]>('/api/actions');
  const trust = usePolled<Trust[]>('/api/trust');
  // Once both have been answered, so that opening the page asks for the titles once.
  const listed = [waiting, failed].every(({ data, problem }) => data || problem);
  const shown = listed ? [...(waiting.data ?? []), ...(failed.data ?? [])] : [];
  const tickets = useTickets(shown.map((action) => action.workItemId));
  const refresh = () => [waiting, failed, newest].forEach((list) => list.refresh());

  return (
    <>
      <h1>Triage</h1>
      <p className="lede">What CKA wants to do to a ticket and needs an answer for, and what became of the rest.</p>

      {/* Once there are cards, "cannot connect" goes in a place kept for it. A line above would push the buttons down. */}
      <Section title="Waiting for an answer" polled={{ ...waiting, problem: waiting.data ? undefined : waiting.problem }}>
        {(actions) => (
          <Waiting
            waiting={actions}
            notRead={waiting.problem}
            newest={newest.data}
            failed={failed.data}
            tickets={tickets}
            refresh={refresh}
          />
        )}
      </Section>

      <Section title="Failed" polled={failed}>
        {(actions) =>
          actions.length ? (
            actions.map((action) => (
              <ProposalCard key={action.id} action={action} tickets={tickets}>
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
