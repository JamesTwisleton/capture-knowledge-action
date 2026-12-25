import { type ReactNode, useEffect, useId, useRef, useState } from 'react';
import { NoAccess, request, useMay } from '../lib/api';

/** Some of these ask the ticket system, which can be slow. */
const NO_ANSWER_MS = 60_000;

export const FAILED_AGAIN = 'Tried again, and it failed again.';

/** One button. */
export type Choice = {
  /** As the back end lists it, such as "POST /api/actions/{id}/retry". Nobody it would refuse sees the button. */
  ask: string;
  label: string;
  look?: 'primary' | 'danger';
  /** What it does, costs and sends, in words. */
  means: string;
  /** What to send, if anything. */
  body?: unknown;
  disabled?: boolean;
};

/** What a reply means, in words. The buttons stay away, unless it failed again or CKA is still at it. */
export type Said = { text: string; buttons?: 'now' | 'when the list is read' };

/** What a person can do about one thing, what each choice costs, and then what became of it. */
export function Answers<T>({
  id,
  thing,
  of,
  choices,
  say,
  became,
  carriedOut,
  refresh,
  children,
}: {
  id?: number;
  /** As the list last had it. */
  thing: T;
  /** Names the thing for a screen reader, which meets each button without its card. */
  of: string;
  choices: Choice[];
  say: (reply: T) => Said;
  /** Said in place of the buttons, when nobody needs to do anything. */
  became?: string | false;
  /** Whether the thing is as this body asked. Then a reply that never came was a yes. */
  carriedOut?: (body: unknown) => boolean;
  refresh: () => void;
  /** Something to fill in first. It goes with the buttons. */
  children?: ReactNode;
}) {
  const may = useMay();
  const costs = useId();
  const status = useRef<HTMLParagraphElement>(null);
  const [sending, setSending] = useState(false);
  const [said, setSaid] = useState<Said>();
  const [problem, setProblem] = useState<{ text: string; body: unknown }>();

  // The list is newer than "trying again". If the thing still waits after that, it failed again.
  useEffect(() => {
    setSaid((said) => (said?.buttons === 'when the list is read' ? { text: FAILED_AGAIN, buttons: 'now' } : said));
    if (problem && carriedOut?.(problem.body)) {
      setProblem(undefined);
      setSaid(say(thing));
    }
  }, [thing]);
  useEffect(() => {
    if (became) setProblem(undefined);
  }, [became]);

  const press = async ({ ask, label, body = {} }: Choice) => {
    status.current?.focus({ preventScroll: true }); // The button goes, and would take the keyboard's place with it.
    setSending(true);
    setProblem(undefined);
    setSaid(undefined);
    const [method, path] = ask.split(' ');
    try {
      const reply = await request<T>(path.replace('{id}', `${id}`), body, NO_ANSWER_MS, method);
      setSaid(say(reply));
    } catch (e) {
      const unsure = e instanceof NoAccess ? '' : ' If it was carried out after all, this will say so soon.';
      setProblem({ text: `“${label}” failed. ${(e as Error).message.replace(/\.?$/, '.')}${unsure}`, body });
    }
    setSending(false);
    refresh(); // After a failure too: it may have been done.
  };

  const last = said && !said.buttons && said.text; // Its own reply says more than its absence from the list.
  const over = last || became || said?.buttons === 'when the list is read';
  const offered = choices.filter(({ ask }) => may(ask));
  return (
    <div className="answers">
      {!over && !sending && (
        <>
          {children}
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
                disabled={choice.disabled}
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
        {sending ? 'Sending your answer…' : last || became || said?.text}
      </p>
      {problem && !over && (
        <p role="alert" className="problem">
          {problem.text}
        </p>
      )}
    </div>
  );
}
