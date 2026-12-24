import { useId, useRef, useState } from 'react';
import { NoAccess, request, useMay } from '../lib/api';

/** Some of these ask the ticket system, which can be slow. */
const NO_ANSWER_MS = 60_000;

/** One button. */
export type Choice<T> = {
  /** As the back end lists it, such as "POST /api/actions/{id}/retry". Nobody it would refuse sees the button. */
  ask: string;
  label: string;
  look?: 'danger';
  /** What it does, costs and sends, in words. */
  means: string;
  /** What to say once it is over. Nothing while the thing still waits, and then the buttons come back. */
  say: (reply: T) => string | false;
};

/** What a person can do about one thing, what each choice costs, and then what became of it. */
export function Answers<T>({
  id,
  of,
  choices,
  became,
  refresh,
}: {
  id: number;
  /** Names the thing for a screen reader, which meets each button without its card. */
  of: string;
  choices: Choice<T>[];
  /** Said in place of the buttons, when nobody needs to do anything. */
  became?: string | false;
  /** Reads the list again. */
  refresh: () => Promise<unknown>;
}) {
  const may = useMay();
  const costs = useId();
  const status = useRef<HTMLParagraphElement>(null);
  const [sending, setSending] = useState(false);
  const [said, setSaid] = useState<string | false>(false);
  const [problem, setProblem] = useState<string>();

  const press = async ({ ask, label, say }: Choice<T>) => {
    status.current?.focus({ preventScroll: true }); // The button goes, and would take the keyboard's place with it.
    setSending(true);
    setProblem(undefined);
    try {
      const reply = await request<T | undefined>(ask.replace('POST ', '').replace('{id}', `${id}`), {}, NO_ANSWER_MS);
      setSaid(reply !== undefined && say(reply));
    } catch (e) {
      const unsure = e instanceof NoAccess ? '' : ' If it was carried out after all, this will say so soon.';
      setProblem(`“${label}” failed. ${(e as Error).message.replace(/\.?$/, '.')}${unsure}`);
    }
    // After a failure too: it may have been done. Until the list says so, the buttons would look as if nothing had been.
    await refresh();
    setSending(false);
  };

  const over = said || became;
  const offered = choices.filter(({ ask }) => may(ask));
  return (
    <div className="answers">
      {!over && !sending && (
        <>
          {offered.map(({ label, means }, i) => (
            <p key={label} id={costs + i} className="muted small">
              <strong>{label}:</strong> {means}
            </p>
          ))}
          {!offered.length && <p className="muted small">Your access lets you read this, and not answer it.</p>}
          <div className="p-actions">
            {offered.map((choice, i) => (
              <button
                key={choice.label}
                className={`btn ${choice.look ?? ''}`}
                onClick={() => press(choice)}
                aria-label={`${choice.label}: ${of}`}
                aria-describedby={costs + i}
              >
                {choice.label}
              </button>
            ))}
          </div>
        </>
      )}
      <p role="status" tabIndex={-1} ref={status}>
        {sending ? 'Sending your answer…' : over}
      </p>
      {problem && !over && (
        <p role="alert" className="problem">
          {problem}
        </p>
      )}
    </div>
  );
}
