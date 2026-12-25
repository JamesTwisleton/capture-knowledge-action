import type { Trust } from '../../lib/api';

/** Fewer decisions than this say little. */
const ENOUGH = 10;

export function TrackRecord({ records }: { records: Trust[] }) {
  return records.map(({ type, windowDays, accepted, rejected }) => {
    const decisions = accepted + rejected;
    return decisions < ENOUGH ? (
      <p key={type} className="muted">
        Shown after {ENOUGH} decisions in {windowDays} days. So far: {decisions}.
      </p>
    ) : (
      <div key={type} className="suggestion">
        <p className="stitle">
          People accepted {accepted} of {decisions} proposed closes in {windowDays} days.
        </p>
        <p>Automatic closing is not available yet.</p>
      </div>
    );
  });
}
