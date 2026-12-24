import Link from 'next/link';
import { type Meeting, usePolled } from '../lib/api';
import { Age } from './Age';
import { Section } from './Section';

const MOST = 50;

/** The newest meetings, and how far each has got. */
export function MeetingList() {
  const meetings = usePolled<Meeting[]>(`/api/meetings?limit=${MOST}`);
  return (
    <Section title="Meetings" polled={meetings}>
      {(list) => (
        <>
          {!list.length && <p className="muted">None captured yet.</p>}
          <ul className="meetings">
            {list.map((meeting) => (
              <li key={meeting.chainId} className="card">
                <h3>
                  {meeting.state === 'STORED' ? (
                    <Link className="tap" href={`/meetings/${meeting.chainId}`}>{meeting.title}</Link>
                  ) : (
                    meeting.title
                  )}
                </h3>
                <p className="muted small">
                  Captured <Age at={meeting.capturedAt} />
                  {meeting.contentType !== 'Unknown' && ` · ${meeting.contentType}`}
                </p>
                <p className="badges">
                  {meeting.state === 'SUMMARISING' && <span className="badge blue">Note not written yet</span>}
                  <Count of={meeting.actions.pending} words="waiting for an answer" look="warn" />
                  <Count of={meeting.unmatched} words="not matched to a ticket" look="warn" />
                  <Count of={meeting.actions.failed} words="failed" look="crit" />
                  <Count of={meeting.actions.applied} words="done" look="good" />
                  <Count of={meeting.actions.rejected} words="rejected" look="dim" />
                </p>
              </li>
            ))}
          </ul>
          {list.length === MOST && <p className="muted">Only the newest {MOST} are listed.</p>}
        </>
      )}
    </Section>
  );
}

function Count({ of, words, look }: { of: number; words: string; look: string }) {
  return of > 0 && <span className={`badge ${look}`}>{`${of} ${words}`}</span>;
}
