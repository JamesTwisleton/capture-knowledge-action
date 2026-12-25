import { percent } from '../../components/ProposalCard';
import type { TrialMeeting } from '../../lib/api';

/** The person's list beside CKA's. A ticket CKA would comment on and also close counts once. */
function compare({ listed, wouldHaveDone }: TrialMeeting) {
  const theirs = listed?.tickets ?? [];
  const ckas = [...new Set((wouldHaveDone ?? []).map(({ workItemId }) => workItemId))];
  return {
    both: theirs.filter((ticket) => ckas.includes(ticket)),
    missed: theirs.filter((ticket) => !ckas.includes(ticket)),
    onlyCka: ckas.filter((ticket) => !theirs.includes(ticket)),
  };
}

export function Total({ meetings }: { meetings: TrialMeeting[] }) {
  const compared = meetings.filter(({ listed }) => listed).map(compare);
  if (!compared.length) return null;
  const count = (of: 'both' | 'missed' | 'onlyCka') => compared.reduce((sum, one) => sum + one[of].length, 0);
  return (
    <p>
      Compared so far: {compared.length} of {meetings.length} meetings. CKA found {count('both')} of the{' '}
      {count('both') + count('missed')} tickets people listed, and {count('onlyCka')} that nobody listed.
    </p>
  );
}

export function Compared({ meeting }: { meeting: TrialMeeting }) {
  const { both, missed, onlyCka } = compare(meeting);
  const did = (ticket: string) =>
    meeting
      .wouldHaveDone!.filter(({ workItemId }) => workItemId === ticket)
      .map(({ type, withoutAsking, confidence }) => {
        const what = type === 'CLOSE' ? 'close it' : 'comment';
        return `CKA would ${withoutAsking ? `${what} by itself` : `ask a person whether to ${what}`} (${percent.format(confidence)} sure)`;
      })
      .join(', and ');
  return (
    <>
      <p className="muted small">Listed by {meeting.listed!.by}.</p>
      <Tickets title="Found by both" tickets={both} say={did} />
      <Tickets title="Missed by CKA" tickets={missed} />
      <Tickets title="Found by CKA only" tickets={onlyCka} say={did} />
    </>
  );
}

function Tickets({ title, tickets, say }: { title: string; tickets: string[]; say?: (ticket: string) => string }) {
  return (
    <>
      <h4>{title}</h4>
      {tickets.length ? (
        <ul className="history" aria-label={title}>
          {tickets.map((ticket) => (
            <li key={ticket}>
              <strong>Ticket {ticket}</strong>
              {say && <span>{say(ticket)}</span>}
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted">None.</p>
      )}
    </>
  );
}
