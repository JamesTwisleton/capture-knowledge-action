import { useEffect, useId, useState } from 'react';
import { Answers } from '../../components/Answers';
import { percent } from '../../components/ProposalCard';
import { Section } from '../../components/Section';
import { type MovePreview, request, type Thresholds, usePolled } from '../../lib/api';

type Name = 'mention' | 'mentionFloor';

const STEP = 5;
/** Below this CKA would post, with nobody asked, what it thinks is more likely wrong than right. */
const LOWEST_AUTOMATIC = 50;

/** Shown only to somebody who may move a line. The one for closes is never here: every close waits for a person. */
export function Lines() {
  const lines = usePolled<Thresholds>('/api/thresholds');
  return (
    <Section title="How sure CKA must be" polled={lines}>
      {(now) => (
        <>
          <p className="muted">A close always waits for a person, however sure CKA is. Nothing here changes that.</p>
          <Line name="mention" title="To comment without asking" lines={now} refresh={lines.refresh} />
          <Line name="mentionFloor" title="To show you anything at all" lines={now} refresh={lines.refresh} />
        </>
      )}
    </Section>
  );
}

function Line({ name, title, lines, refresh }: { name: Name; title: string; lines: Thresholds; refresh: () => void }) {
  const now = lines[name];
  const id = useId();
  const [chosen, setTo] = useState<number>();
  const offered = places(name, lines);
  const to = offered.find((place) => place === chosen); // The other line may have moved past it.
  const { preview, problem } = usePreview(name, now, to);
  // Moved, by this person or another: what was chosen was chosen against the old place.
  useEffect(() => setTo(undefined), [now]);

  return (
    <article className="suggestion" aria-label={title}>
      <p className="stitle">
        {title}: {percent.format(now)}
      </p>
      <Answers
        thing={lines}
        of={title}
        choices={[
          {
            ask: 'PUT /api/thresholds',
            label: to === undefined ? 'Change' : `Change to ${percent.format(to)}`,
            means: 'counts from the next meeting. What waits still waits, and nothing is sent now. Your name is recorded with it.',
            body: { [name]: to, from: preview?.from },
            disabled: !preview,
          },
        ]}
        say={(reply) => ({ text: `It was set to ${percent.format(reply[name])}.`, buttons: 'now' })}
        carriedOut={(body) => (body as Partial<Thresholds>)[name] === now}
        refresh={() => {
          setTo(undefined);
          refresh();
        }}
      >
        <div className="choose">
          <label htmlFor={id}>Change it to</label>
          <select id={id} value={to ?? ''} onChange={(e) => setTo(e.target.value ? Number(e.target.value) : undefined)}>
            <option value="">Choose, to see what it would have changed</option>
            {offered.map((place) => (
              <option key={place} value={place}>
                {percent.format(place)}
              </option>
            ))}
          </select>
        </div>
        <div aria-live="polite">
          {to !== undefined && !preview && !problem && <p>Looking at the last weeks…</p>}
          {preview && <p>{wouldHave(name, preview)}</p>}
          {problem && <p className="problem">{problem}</p>}
        </div>
      </Answers>
    </article>
  );
}

/** Every 5%, on its own side of the other line. */
function places(name: Name, { mention, mentionFloor }: Thresholds) {
  const all = Array.from({ length: 100 / STEP }, (_, i) => ((i + 1) * STEP) / 100);
  return name === 'mention'
    ? all.filter((place) => place > mentionFloor && place >= LOWEST_AUTOMATIC / 100 && place !== mention)
    : all.filter((place) => place < mention && place !== mentionFloor);
}

/** What the last weeks would have been like. Undefined until the answer is about this very move. */
function usePreview(name: Name, now: number, to?: number) {
  const [answer, setAnswer] = useState<{ preview?: MovePreview; problem?: string }>();
  useEffect(() => {
    if (to === undefined) return;
    let wanted = true;
    setAnswer(undefined);
    request<MovePreview>(`/api/thresholds/preview?${name}=${to}`)
      .then((preview) => wanted && setAnswer({ preview }))
      .catch((e: Error) => wanted && setAnswer({ problem: `${e.message} Choose again to ask again.` }));
    return () => {
      wanted = false;
    };
  }, [name, now, to]);
  return to === undefined || !answer ? {} : answer;
}

function wouldHave(name: Name, { from, to, windowDays, comments, mentions }: MovePreview) {
  const { accepted, rejected, waiting, automatic } = comments;
  const [low, high] = [from, to].sort((a, b) => a - b).map((line) => percent.format(line));
  const scored = `In the last ${windowDays} days, what scored from ${low} up to ${high} was`;
  const became = `these comments: ${accepted} accepted and ${rejected} rejected by people or their assistants, ${waiting} still waiting, and ${automatic} that CKA posted, or tried to post, without asking.`;
  const unmatched = `And these unmatched mentions: ${mentions.linked} linked, ${mentions.dismissed} dismissed and ${mentions.open} open.`;
  if (name === 'mention') {
    return to < from
      ? `${scored} ${became} CKA would have posted them all without asking${rejected ? ', the rejected ones too' : ''}, up to its limit for each meeting.`
      : `${scored} ${automatic} comments that CKA posted, or tried to post, without asking. They would have waited for a person.`;
  }
  // From before the line was raised to where it is.
  const known = [...Object.values(comments), ...Object.values(mentions)].some(Boolean) ? `${scored}, at least, ${became} ${unmatched} ` : '';
  return to > from
    ? `${scored} ${became} ${unmatched} Nobody would have seen any of them, nor a spoken request to close one of those tickets.`
    : `${known}CKA proposed only what reached the line at the time, so it cannot say how many more it would have shown you. It may be many: every open ticket that scores ${low} or more gets a proposal, after every meeting.`;
}
