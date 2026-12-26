import { useEffect, useId, useRef, useState } from 'react';
import { NoAccess, type Prompt, request } from '../../lib/api';
import { useDraft } from './draft';

/** Saves a new version of one prompt. Nothing is ever replaced, so there is nothing to be undone. */
export function Editor({
  contentType,
  now,
  start,
  onClose,
}: {
  /** Empty while nobody has named it. */
  contentType: string;
  /** The version in use, if it has one. A name that has one is edited, and not added again. */
  now?: Prompt;
  /** The version whose text to begin with. None for a name that has no prompt. */
  start?: Prompt;
  /** Given the version that was saved, or nothing if it was given up. */
  onClose: (saved?: number) => void;
}) {
  const draft = useDraft(start ? contentType : '');
  const [kept] = useState(draft.read);
  const [text, setText] = useState(kept?.text ?? start?.instructions ?? '');
  const [based] = useState(kept ? kept.based : now?.version);
  useEffect(() => {
    if (text !== (start?.instructions ?? '') || (!start && contentType)) draft.keep({ contentType, based, text });
    else draft.drop();
  }, [text, contentType]);
  const close = (saved?: number) => {
    draft.drop();
    onClose(saved);
  };
  const [sending, setSending] = useState(false);
  const [problem, setProblem] = useState<string>();
  const field = useRef<HTMLTextAreaElement>(null);
  const id = useId();
  useEffect(() => {
    if (!start) return; // The name is written first.
    field.current?.focus({ preventScroll: true }); // The button that opened this has gone, and may have been far below.
    field.current?.scrollIntoView({ block: 'center' });
  }, [start]);

  const same = text === now?.instructions;
  const taken = !start && now;
  const save = async () => {
    setSending(true);
    setProblem(undefined);
    try {
      const { version } = await request<Prompt>('/api/prompts', { contentType, instructions: text });
      close(version);
    } catch (e) {
      const unsure = e instanceof NoAccess ? '' : ' If it was saved after all, this will say so soon.';
      setProblem(`Saving failed. ${(e as Error).message.replace(/\.?$/, '.')}${unsure}`);
      setSending(false);
    }
  };
  const giveUp = () => {
    if (same || text === (start?.instructions ?? '') || confirm('Throw away what you wrote?')) close();
  };

  return (
    <div className="field">
      <label htmlFor={id}>What to tell the AI model</label>
      <textarea id={id} ref={field} rows={14} value={text} readOnly={sending} onChange={(e) => setText(e.target.value)} aria-describedby={`${id}means`} />
      {kept && !same && <p>This is what you were writing. It is not saved yet.</p>}
      <p id={`${id}means`} className="muted small">
        Sent to the AI model with the transcript of each meeting that uses it, so a long one costs a little more every time.
        Saving counts from the next summary. It changes no note that is already written, and keeps every earlier version.
      </p>
      {now && !sending && (same ? now.version !== start?.version : now.version !== based) && (
        <p className="problem" role="alert">
          {same && `This text is in use now, as version ${now.version}.`}
          {!same && taken && `${contentType} has a prompt already, which is below. Copy what you want to keep, cancel, and edit that one.`}
          {!same && !taken && `Version ${now.version} was saved while you were editing, and is below. Saving yours puts it in use instead.`}
        </p>
      )}
      {now && now.version !== based && !same && <p className="plain prompt">{now.instructions}</p>}
      {problem && !same && (
        <p className="problem" role="alert">
          {problem}
        </p>
      )}
      <div className="buttons">
        <button className="btn primary" onClick={save} disabled={sending || same || !text.trim() || !contentType || !!taken}>
          {sending ? 'Saving…' : 'Save'}
        </button>
        <button className="btn" onClick={giveUp} disabled={sending}>
          Cancel
        </button>
      </div>
    </div>
  );
}
