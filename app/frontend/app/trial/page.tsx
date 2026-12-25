'use client';

import { Age } from '../../components/Age';
import { Answers } from '../../components/Answers';
import { Section } from '../../components/Section';
import { request, type Trial, useMay, usePolled } from '../../lib/api';
import { useKept } from '../../lib/use-kept';
import { Compared, Total } from './compared';
import { ListTickets } from './list-tickets';

export default function TrialPage() {
  const trial = usePolled<Trial>('/api/trial');
  // The banner, too, should change at once.
  const refresh = () => {
    trial.refresh();
    request('/api/me').catch(() => {});
  };
  return (
    <>
      <h1>Trial</h1>
      <p className="lede">
        In trial mode CKA judges each meeting and records what it would do, and changes no ticket. Afterwards you can compare
        that with what the people in the meeting say was discussed.
      </p>
      <Section title="Trial mode" polled={trial}>
        {({ mode }) => <Switch mode={mode} refresh={refresh} />}
      </Section>
      <Section title="Meetings in the trial" polled={trial}>
        {({ meetings }) => <Meetings meetings={meetings} refresh={trial.refresh} />}
      </Section>
    </>
  );
}

function Switch({ mode, refresh }: { mode: Trial['mode']; refresh: () => void }) {
  const may = useMay();
  return (
    <div className="card">
      <p>
        Trial mode is <strong>{mode.on ? 'on' : 'off'}</strong>.{' '}
        {!mode.known && 'CKA’s database no longer says whether it was, so CKA changes no ticket until an administrator switches it.'}
        {mode.changedAt && (
          <span className="muted">
            {mode.changedBy} switched it {mode.on ? 'on' : 'off'} <Age at={mode.changedAt} />.
          </span>
        )}
      </p>
      {may('PUT /api/trial') ? (
        <Answers
          thing={mode}
          of="trial mode"
          choices={[
            mode.on
              ? {
                  ask: 'PUT /api/trial',
                  label: 'Switch off',
                  look: 'danger',
                  means:
                    'CKA comments on tickets again, for meetings it judges from then on. Nothing is ever posted about a meeting that was in the trial.',
                  body: { on: false },
                }
              : {
                  ask: 'PUT /api/trial',
                  label: 'Switch on',
                  look: 'primary',
                  means:
                    'CKA stops changing tickets. Proposals already waiting cannot be accepted until it is off again. A meeting judged meanwhile stays in the trial for good.',
                  body: { on: true },
                },
          ]}
          say={(reply) => ({ text: `Trial mode is now ${(reply as unknown as Trial).mode.on ? 'on' : 'off'}.`, buttons: 'now' })}
          refresh={refresh}
        />
      ) : (
        <p className="muted small">An administrator can switch it.</p>
      )}
    </div>
  );
}

function Meetings({ meetings, refresh }: { meetings: Trial['meetings']; refresh: () => void }) {
  const kept = useKept(meetings, ({ chainId }) => chainId);
  if (!kept.length) return <p className="muted">None. CKA lists a meeting here when it has judged it in trial mode.</p>;
  return (
    <>
      <p className="muted">
        Ask somebody who was there to list the tickets before they look at Triage. What CKA would have done is shown here only
        after that.
      </p>
      <Total meetings={meetings} />
      {kept.map(({ thing: meeting }) => (
        <article key={meeting.chainId} className="card" aria-label={meeting.title}>
          <h3>{meeting.title}</h3>
          <p className="muted small">
            Captured <Age at={meeting.capturedAt} />
          </p>
          {meeting.listed ? <Compared meeting={meeting} /> : <ListTickets meeting={meeting} refresh={refresh} />}
        </article>
      ))}
    </>
  );
}
