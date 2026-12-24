import { Age } from '../components/Age';
import type { Provider } from '../lib/api';

const NAMES: Record<string, string> = {
  capture: 'Meeting recordings',
  knowledge: 'Notes',
  llm: 'Summaries',
  decision: 'Ticket matching',
  workitem: 'Tickets',
  eventbus: 'Message queue',
  audit: 'Audit log',
};

function badge({ state, checkedAt }: Provider) {
  if (state === 'OFF') return { label: 'Off', style: 'dim' };
  // The back end calls one it has not asked yet "down". For five minutes after a start that is
  // true of the paid ones, and it is not a fault.
  if (!checkedAt) return { label: 'Not checked yet', style: 'dim' };
  return state === 'UP' ? { label: 'Working', style: 'good' } : { label: 'Not working', style: 'crit' };
}

export function Providers({ providers }: { providers: Provider[] }) {
  return (
    <ul className="stack-grid">
      {providers.map((provider) => {
        const { label, style } = badge(provider);
        return (
          <li key={provider.capability} className="stack-cell">
            <div className="cat">{NAMES[provider.capability] ?? provider.capability}</div>
            <span className={`badge ${style}`}>{label}</span>
            {provider.checkedAt && (
              <>
                <p className="val">{provider.detail}</p>
                <p className="muted small">
                  Checked <Age at={provider.checkedAt} />
                </p>
              </>
            )}
          </li>
        );
      })}
    </ul>
  );
}
