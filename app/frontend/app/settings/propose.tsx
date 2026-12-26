import { type FormEvent, useState } from 'react';
import { request, type Setting, type SettingsProposal, useMay } from '../../lib/api';
import { FOLDER, label } from './words';

const PROPOSE = 'POST /api/configuration/proposals';

export function Propose({ settings, refresh }: { settings: Setting[]; refresh: () => void }) {
  const may = useMay();
  const [name, setName] = useState('');
  const [value, setValue] = useState('');
  const [said, setSaid] = useState<{ text: string; problem?: boolean }>();
  const [sending, setSending] = useState(false);
  const offered = settings.filter(({ canBeProposed }) => canBeProposed);
  const chosen = offered.find((setting) => setting.name === name);
  if (!may(PROPOSE)) return null;

  const choose = (name: string) => {
    setName(name);
    setValue(offered.find((setting) => setting.name === name)?.value ?? '');
    setSaid(undefined);
  };
  const propose = async (event: FormEvent) => {
    event.preventDefault();
    setSending(true);
    setSaid(undefined);
    // Somebody may well paste the folder's whole address.
    const to = name === FOLDER ? (/\/folders\/([\w-]+)/.exec(value)?.[1] ?? value) : value;
    try {
      const { id } = await request<SettingsProposal>('/api/configuration/proposals', { changes: { [name]: to } }, 60_000);
      setSaid({ text: `Proposed. Proposal ${id} is under “Waiting for approval”.` });
    } catch (e) {
      setSaid({ text: (e as Error).message, problem: true });
    }
    setSending(false);
    refresh();
  };

  return (
    <form className="card choose" onSubmit={propose}>
      <label>
        What should change?
        <select value={name} onChange={(event) => choose(event.target.value)}>
          <option value="">Choose one</option>
          {offered.map(({ name }) => (
            <option key={name} value={name}>
              {label(name)}
            </option>
          ))}
        </select>
      </label>
      {chosen && (
        <label>
          To what?
          {chosen.choices ? (
            <select value={value} onChange={(event) => setValue(event.target.value)}>
              {chosen.choices.map((choice) => (
                <option key={choice}>{choice}</option>
              ))}
            </select>
          ) : (
            <input value={value} onChange={(event) => setValue(event.target.value)} autoComplete="off" spellCheck={false} />
          )}
        </label>
      )}
      <p className="muted small">
        Proposing changes nothing. Never put a key or a password here: those go in files, as the README says.
      </p>
      <button className="btn" disabled={!chosen || value === (chosen.value ?? '') || sending}>
        Propose
      </button>
      <p role="status" className={said?.problem ? 'problem' : undefined}>
        {said?.text}
      </p>
    </form>
  );
}
