'use client';

import { useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { Section } from '../../components/Section';
import { type Meeting, type Prompt, useMay, usePolled } from '../../lib/api';
import { useDraft } from './draft';
import { Editor } from './editor';

/** For a meeting whose name has no prompt of its own. */
const FALLBACK = 'General';

export default function PromptsPage() {
  const prompts = usePolled<Prompt[]>('/api/prompts');
  return (
    <>
      <h1>Prompts</h1>
      <p className="lede">
        What the AI model is told when it summarises a meeting. A change counts from the next summary, and the notes you
        already have stay as they are.
      </p>
      <Section title="Prompts by meeting name" polled={prompts}>
        {(all) => <Prompts all={all} refresh={prompts.refresh} />}
      </Section>
    </>
  );
}

function Prompts({ all, refresh }: { all: Prompt[]; refresh: () => void }) {
  const types = [...new Set(all.map(({ contentType }) => contentType))].sort((a, b) => a.localeCompare(b));
  return (
    <>
      {/* First, because a new card above it would push it off the screen. */}
      <NewPrompt all={all} refresh={refresh} />
      {types.map((type) => (
        // Newest first, as the back end lists them.
        <OnePrompt key={type} versions={all.filter(({ contentType }) => contentType === type)} refresh={refresh} />
      ))}
    </>
  );
}

function OnePrompt({ versions, refresh }: { versions: Prompt[]; refresh: () => void }) {
  const [now, ...older] = versions;
  const { contentType, version, instructions } = now;
  const [saved, setSaved] = useState<number>();
  const status = useRef<HTMLParagraphElement>(null);
  const mayEdit = useMay()('POST /api/prompts');
  const draft = useDraft(contentType);
  const [startFrom, setStartFrom] = useState(() => {
    const kept = draft.read();
    return mayEdit && kept && kept.text !== instructions ? now : undefined; // It was saved if they are the same.
  });

  const edit = (from: Prompt) => {
    setStartFrom(from);
    setSaved(undefined);
  };
  return (
    <article className="card" aria-label={contentType}>
      <h3>{contentType}</h3>
      <p className="muted small">
        Version {version} is in use, for {contentType === FALLBACK ? 'every meeting without a prompt of its own' : 'meetings with exactly this name'}.
      </p>
      {/* Above the text, which may be a longer one now and would push it off the screen. */}
      <p role="status" tabIndex={-1} ref={status}>
        {saved && saved >= version && `Saved as version ${saved}. The next summary uses it.`}
      </p>
      {startFrom ? (
        <Editor
          contentType={contentType}
          now={now}
          start={startFrom}
          onClose={(saved) => {
            flushSync(() => {
              setStartFrom(undefined);
              setSaved(saved);
            });
            showAndFocus(status.current); // The buttons go, and would take the keyboard's place with them.
            refresh();
          }}
        />
      ) : (
        <>
          <p className="plain prompt">{instructions}</p>
          {mayEdit && (
            <button className="btn" onClick={() => edit(now)} aria-label={`Edit: ${contentType}`}>
              Edit
            </button>
          )}
        </>
      )}
      {older.length > 0 && (
        <details>
          <summary>Earlier versions ({older.length})</summary>
          {older.map((old) => (
            <div key={old.version} role="group" aria-label={`Version ${old.version}`}>
              <h4>Version {old.version}</h4>
              <p className="plain prompt">{old.instructions}</p>
              {mayEdit && !startFrom && (
                <button className="btn" onClick={() => edit(old)} aria-label={`Use this text again: version ${old.version} of ${contentType}`}>
                  Use this text again
                </button>
              )}
            </div>
          ))}
        </details>
      )}
    </article>
  );
}

function NewPrompt({ all, refresh }: { all: Prompt[]; refresh: () => void }) {
  const draft = useDraft('');
  const [open, setOpen] = useState(() => !!draft.read());
  const [name, setName] = useState(() => draft.read()?.contentType ?? '');
  const [saved, setSaved] = useState<{ type: string; version: number }>();
  const status = useRef<HTMLParagraphElement>(null);
  const may = useMay();
  if (!may('POST /api/prompts')) return null;

  const type = name.trim();
  const inUse = (type?: string) => all.find(({ contentType }) => contentType === type); // The newest is first.
  return (
    <article className="card" aria-label="A prompt for another meeting">
      <h3>A prompt for another meeting</h3>
      {open ? (
        <>
          <NameField name={name} setName={setName} types={all.map(({ contentType }) => contentType)} />
          <Editor
            contentType={type}
            now={inUse(type)}
            onClose={(done) => {
              flushSync(() => {
                setOpen(false);
                setSaved(done ? { type, version: done } : undefined);
                setName('');
              });
              showAndFocus(status.current);
              refresh();
            }}
          />
        </>
      ) : (
        <button
          className="btn"
          onClick={() => {
            setOpen(true);
            setSaved(undefined);
          }}
        >
          Add a prompt
        </button>
      )}
      <p role="status" tabIndex={-1} ref={status}>
        {saved && saved.version >= (inUse(saved.type)?.version ?? 0) && `Saved. The next summary of a meeting called ${saved.type} uses it.`}
      </p>
    </article>
  );
}

/** Once the editor has gone from the page. In the middle, because the bar at the top hides what is under it. */
const showAndFocus = (status: HTMLElement | null) => {
  status?.focus({ preventScroll: true });
  status?.scrollIntoView({ block: 'center' });
};

/** The name must match exactly, so this offers those of recent meetings that have no prompt. */
function NameField({ name, setName, types }: { name: string; setName: (name: string) => void; types: string[] }) {
  const { data = [] } = usePolled<Meeting[]>('/api/meetings');
  const names = new Set(data.map(({ contentType }) => contentType).filter((type) => type !== 'Unknown' && !types.includes(type)));
  return (
    <div className="field">
      <label htmlFor="meeting-name">The meeting’s name</label>
      <input
        id="meeting-name"
        value={name}
        onChange={(e) => setName(e.target.value)}
        list="recent-names"
        autoComplete="off"
        autoCapitalize="off"
        autoCorrect="off"
        spellCheck={false}
        autoFocus
        aria-describedby="exact-name"
      />
      <datalist id="recent-names">
        {[...names].map((type) => (
          <option key={type} value={type} />
        ))}
      </datalist>
      <p id="exact-name" className="muted small">
        Exactly as it is in the calendar, capital letters too, or the prompt is never used. Leave out the date.
      </p>
    </div>
  );
}
