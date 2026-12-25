import { type MouseEvent, useEffect, useRef, useState } from 'react';
import { Age } from '../components/Age';
import { request, type UnstoredCapture, useMay } from '../lib/api';

const STUCK_AFTER_MS = 10 * 60_000;
const SAY_ASKED_FOR_MS = 60_000;

export function StuckMeetings({ captures, refresh }: { captures: UnstoredCapture[]; refresh: () => void }) {
  const status = useRef<HTMLParagraphElement>(null);
  // An object, so that asking for the same title again is a change, and starts the minute again.
  const [asked, setAsked] = useState<{ title: string }>();
  useEffect(() => {
    if (!asked) return;
    const timer = setTimeout(() => setAsked(undefined), SAY_ASKED_FOR_MS);
    return () => clearTimeout(timer);
  }, [asked]);

  // A meeting is on this list from the moment it is captured, and the back end does not know which
  // are waiting their turn and which failed. Only time tells.
  const stuck = captures.filter((c) => Date.now() - new Date(c.capturedAt).getTime() > STUCK_AFTER_MS);
  const waiting = captures.length - stuck.length;
  return (
    <>
      {stuck.map((capture) => (
        // Captured again is a new row, or its button would still be off from last time.
        <StuckMeeting key={capture.sourceId + capture.capturedAt} {...capture} refresh={refresh} onAsked={(button) => {
          // This row is about to go. Somebody who has moved on meanwhile stays where they are.
          // Safari puts the focus on nothing after a tap.
          if ([button, document.body].includes(document.activeElement as HTMLElement)) status.current?.focus({ preventScroll: true });
          setAsked({ title: capture.title });
        }} />
      ))}
      <p className="muted" role="status" tabIndex={-1} ref={status}>
        {asked && `Asked for ${asked.title}. It is captured again if its recording is still in the folder.`}
      </p>
      {!stuck.length && <p className="muted">None.</p>}
      {waiting > 0 && <p className="muted">Captured in the last 10 minutes, with no note yet: {waiting}.</p>}
    </>
  );
}

function StuckMeeting({
  sourceId,
  title,
  capturedAt,
  refresh,
  onAsked,
}: UnstoredCapture & { refresh: () => void; onAsked: (button: HTMLElement) => void }) {
  const [step, setStep] = useState<'idle' | 'sending' | 'asked'>('idle');
  const [problem, setProblem] = useState<string>();
  const mayDecide = useMay()('POST /api/captures/unstored/retry');

  const retry = async ({ currentTarget }: MouseEvent<HTMLElement>) => {
    if (step !== 'idle') return;
    setStep('sending');
    setProblem(undefined);
    try {
      await request('/api/captures/unstored/retry', { sourceId });
      // The button stays off until the refreshed list drops this meeting: a second retry is refused.
      setStep('asked');
      onAsked(currentTarget);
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
        Captured <Age at={capturedAt} />, but its note has not been written.{' '}
        {mayDecide ? 'Trying again pays for another summary.' : 'An approver can ask CKA to try again.'}
      </p>
      {mayDecide && (
        <button className="btn" onClick={retry} aria-disabled={step !== 'idle'} aria-label={`Try again: ${title}`}>
          Try again
        </button>
      )}
      {problem && <p role="alert">{problem}</p>}
    </div>
  );
}
