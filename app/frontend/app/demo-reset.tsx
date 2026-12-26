import { useId, useRef, useState } from 'react';
import { NoAccess, request, useMay } from '../lib/api';

/** GitHub asks for a second between changes, and the first reset makes 40 issues. */
const NO_ANSWER_MS = 10 * 60_000;

/** Only in demo mode, where every meeting and note may be deleted. The back end checks that again, and much more. */
export function DemoReset() {
  const may = useMay();
  const id = useId();
  const status = useRef<HTMLParagraphElement>(null);
  const [repository, setRepository] = useState('');
  const [step, setStep] = useState<'idle' | 'resetting' | 'done'>('idle');
  const [problem, setProblem] = useState<string>();

  const reset = async () => {
    // The form goes, and would take the keyboard's place with it. In the middle, because the bar at the top hides what is under it.
    status.current?.focus({ preventScroll: true });
    status.current?.scrollIntoView({ block: 'center' });
    setStep('resetting');
    setProblem(undefined);
    try {
      await request('/api/demo/reset', { repository: repository.trim() }, NO_ANSWER_MS);
      setStep('done');
      setRepository(''); // Typed again for the next one.
    } catch (e) {
      const unsure = !(e instanceof NoAccess) && (e as Error).message.startsWith('Cannot connect');
      setProblem((e as Error).message + (unsure ? ' If the reset had started, it is still going. Wait two minutes before you reset again.' : ''));
      setStep('idle');
    }
  };

  return (
    <div className="warning-box">
      <p>This is the demo. The meetings called “Demo data: …” are invented, and so is every decision about them.</p>
      {may('POST /api/demo/reset') && (
        <>
          {/* Above the form, which comes back and would push it off a phone's screen. */}
          <p role="status" tabIndex={-1} ref={status}>
            {step === 'resetting' && 'Resetting. You can leave this page, and it will carry on. Wait two minutes before you reset again.'}
            {step === 'done' && 'Done. The demo is back as it was at the start. Reload the page to clear what was on it before.'}
          </p>
          {problem && (
            <p role="alert" className="problem">
              {problem}
            </p>
          )}
          {step !== 'resetting' && (
            <form
              className="field"
              onSubmit={(e) => {
                e.preventDefault();
                reset();
              }}
            >
              <div id={`${id}means`}>
                <p>
                  <strong>Reset the demo</strong> puts its GitHub tickets back as they were and deletes CKA’s comments on them.
                  Then it <strong>deletes every meeting, decision and note here</strong>, and every change to the prompts and to how
                  sure CKA must be, and puts the invented meetings back. This cannot be undone.
                </p>
                <p className="small">
                  First move the recording out of the watched folder. A reset asks the AI that scores tickets one small question. The
                  first reset takes about a minute, and later ones a few seconds.
                </p>
              </div>
              <label htmlFor={id}>To confirm, type the demo’s GitHub repository, as owner/name</label>
              <input
                id={id}
                value={repository}
                onChange={(e) => setRepository(e.target.value)}
                autoComplete="off"
                autoCapitalize="off"
                autoCorrect="off"
                spellCheck={false}
              />
              <button className="btn danger" disabled={!/^[^/\s]+\/[^/\s]+$/.test(repository.trim())} aria-describedby={`${id}means`}>
                Reset the demo
              </button>
            </form>
          )}
        </>
      )}
    </div>
  );
}
