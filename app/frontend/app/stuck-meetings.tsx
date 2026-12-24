import { useState } from 'react';
import { Age } from '../components/Age';
import { request, type UnstoredCapture } from '../lib/api';

const STUCK_AFTER_MS = 10 * 60_000;

export function StuckMeetings({ captures, refresh }: { captures: UnstoredCapture[]; refresh: () => void }) {
  // A meeting is on this list from the moment it is captured, so most are only waiting their turn.
  const stuck = captures.filter((c) => Date.now() - new Date(c.capturedAt).getTime() > STUCK_AFTER_MS);
  const waiting = captures.length - stuck.length;
  return (
    <>
      {stuck.map((capture) => (
        <StuckMeeting key={capture.title} {...capture} refresh={refresh} />
      ))}
      {!stuck.length && <p className="muted">None.</p>}
      {waiting > 0 && <p className="muted">Being written up now: {waiting}.</p>}
    </>
  );
}

function StuckMeeting({ title, capturedAt, refresh }: UnstoredCapture & { refresh: () => void }) {
  const [step, setStep] = useState<'idle' | 'sending' | 'asked'>('idle');
  const [problem, setProblem] = useState<string>();

  const retry = async () => {
    setStep('sending');
    setProblem(undefined);
    try {
      await request('/api/captures/unstored/retry', { title });
      // The button stays off until the refreshed list drops this meeting: a second retry is refused.
      setStep('asked');
    } catch (e) {
      setProblem((e as Error).message);
      setStep('idle');
    }
    refresh();
  };

  return (
    <div className="warning-box">
      <h3>{title}</h3>
      <p>
        Captured <Age at={capturedAt} />, but its note has not been written. Trying again pays for another
        summary.
      </p>
      <button className="btn" onClick={retry} disabled={step !== 'idle'} aria-label={`Try again: ${title}`}>
        {step === 'idle' ? 'Try again' : 'Asked'}
      </button>
      {problem && <p role="alert">{problem}</p>}
    </div>
  );
}
