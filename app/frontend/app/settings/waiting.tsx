import { useEffect, useMemo, useState } from 'react';
import { Age } from '../../components/Age';
import { Answers, type Choice } from '../../components/Answers';
import { request, type SettingsProposal } from '../../lib/api';
import { useKept } from '../../lib/use-kept';
import { InWords } from './in-words';
import { label, type Values } from './words';

const CHECKING = 'CKA is checking the connections. That can take 30 seconds.';
/** The settings that decide which folder is watched. */
const CAPTURE = /^cka\.(provider\.capture|capture\.)/;

export const outcome = ({ state, decidedBy, reason }: SettingsProposal) =>
  ({
    PROPOSED: 'Waiting.',
    CHECKING,
    SWITCHED: `Approved by ${decidedBy}. CKA went over to it.`,
    FAILED: `Not switched to, so nothing changed. ${reason}`,
    DISCARDED: `Discarded by ${decidedBy}.`,
  })[state];

/** Whether somebody may still do something about it. */
export const isOpen = ({ state, outOfDate }: SettingsProposal) =>
  state === 'PROPOSED' || state === 'CHECKING' || (state === 'FAILED' && !outOfDate);

export function Waiting({ proposals, values, refresh }: { proposals: SettingsProposal[]; values: Values; refresh: () => void }) {
  const kept = useKept(useMemo(() => proposals.filter(isOpen), [proposals]), ({ id }) => id);
  if (!kept.length) return <p className="muted">None.</p>;
  return kept.map(({ thing }) => (
    <Card
      key={thing.id}
      proposal={proposals.find(({ id }) => id === thing.id) ?? thing}
      values={values}
      refresh={refresh}
    />
  ));
}

function Card({ proposal, values, refresh }: { proposal: SettingsProposal; values: Values; refresh: () => void }) {
  const { id, state, changes, outOfDate, proposedBy, proposedAt } = proposal;
  const [includeOlder, setIncludeOlder] = useState(false);
  const canApprove = isOpen(proposal) && !outOfDate;
  const older = useOlder(proposal, canApprove);
  const name = `Proposal ${id}`;

  const choices: Choice[] = [
    {
      ask: 'POST /api/configuration/proposals/{id}/discard',
      label: 'Discard',
      look: 'danger',
      means: 'nothing changes. This cannot be undone.',
    },
  ];
  if (canApprove) {
    choices.unshift({
      ask: 'POST /api/configuration/proposals/{id}/approve',
      label: 'Approve',
      look: 'primary',
      means:
        'CKA checks the connections, and uses these settings from then on if they all work. The check asks each AI service one very short question. If one does not work, nothing changes.',
      body: { includeOlder },
      disabled: older.counting,
    });
  }

  return (
    <article className="card proposal" aria-label={name}>
      <h3>{name}</h3>
      <p className="p-meta">
        From {proposedBy}, <Age at={proposedAt} />.
      </p>
      <ul className="changes-list">
        {changes.map(({ setting, from, to }) => (
          <li key={setting}>
            <strong>{label(setting)}:</strong> from {from || 'nothing'} to <mark>{to || 'nothing'}</mark>
          </li>
        ))}
      </ul>
      {canApprove && (
        <>
          <p>If you approve this, CKA works like this:</p>
          <InWords values={values} instead={{ ...values, ...Object.fromEntries(changes.map(({ setting, to }) => [setting, to])) }} />
        </>
      )}
      {state === 'FAILED' && <p className="problem">{outcome(proposal)}</p>}
      {outOfDate && isOpen(proposal) && (
        <p className="problem">The settings have changed since this was proposed, so nobody can approve it. Propose it again.</p>
      )}
      <Answers
        id={id}
        thing={proposal}
        of={name}
        choices={choices}
        say={(reply) =>
          reply.state === 'CHECKING'
            ? { text: CHECKING, buttons: 'when the list is read', ifItFails: 'CKA checked, and did not switch.' }
            : { text: outcome(reply) }
        }
        became={(state === 'CHECKING' || !isOpen(proposal)) && outcome(proposal)}
        refresh={refresh}
      >
        {older.problem && <p className="problem">CKA could not count the recordings in the folder. {older.problem}</p>}
        {!!older.count && (
          <label className="older">
            <input type="checkbox" checked={includeOlder} onChange={(event) => setIncludeOlder(event.target.checked)} />
            <span>
              Capture the {older.count} older recordings in this folder too. That pays for a summary of each, and CKA may comment on
              tickets about work that finished long ago. If you leave this out, CKA skips them.
            </span>
          </label>
        )}
      </Answers>
    </article>
  );
}

/** Asked once for each card, because CKA has to look in the folder. */
function useOlder({ id, changes }: SettingsProposal, canApprove: boolean) {
  const asks = canApprove && changes.some(({ setting }) => CAPTURE.test(setting));
  const [older, setOlder] = useState<{ counting: boolean; count?: number; problem?: string }>({ counting: asks });
  useEffect(() => {
    if (!asks) return setOlder({ counting: false });
    let here = true;
    request<{ count: number }>(`/api/configuration/proposals/${id}/older-recordings`, undefined, 60_000)
      .then(({ count }) => here && setOlder({ counting: false, count }))
      .catch((e: Error) => here && setOlder({ counting: false, problem: e.message }));
    return () => {
      here = false;
    };
  }, [id, asks]);
  return older;
}
