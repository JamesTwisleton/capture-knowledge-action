import { Answers, type Choice } from '../../components/Answers';
import { percent } from '../../components/ProposalCard';
import { Section } from '../../components/Section';
import { type Suggestion, usePolled } from '../../lib/api';
import { useKept } from '../../lib/use-kept';

/** Shown only to somebody who may read it: it asks for its own data. */
export function Suggestions() {
  const suggestions = usePolled<Suggestion[]>('/api/suggestions');
  return (
    <Section title="Suggestions" polled={suggestions}>
      {(list) => <List suggestions={list} refresh={suggestions.refresh} />}
    </Section>
  );
}

function List({ suggestions, refresh }: { suggestions: Suggestion[]; refresh: () => void }) {
  const id = ({ kind, from, to }: Suggestion) => `${kind} ${from} ${to}`;
  const kept = useKept(suggestions, id);
  if (!kept.length) return <p className="muted">None. CKA suggests something once enough of your decisions agree.</p>;
  return kept.map(({ thing, gone }) => (
    <article key={id(thing)} className="suggestion" aria-label={wording(thing).title}>
      <p className="stitle">{wording(thing).title}</p>
      <p>
        {wording(thing).because} That is {thing.supporting} of {thing.decisions} decisions in {thing.windowDays} days.
      </p>
      <p>{thing.caution}</p>
      {thing.kind === 'CHANGE_MODEL' ? (
        <p>{gone ? 'CKA no longer suggests this.' : 'This is done in CKA’s settings, and not here.'}</p>
      ) : (
        <Answers
          thing={thing}
          of={wording(thing).title}
          choices={[move(thing)]}
          say={() => ({ text: move(thing).done })}
          became={gone && 'CKA no longer suggests this. The line may have been moved, by you or by somebody else.'}
          refresh={refresh}
        />
      )}
    </article>
  ));
}

function wording({ kind, from, to }: Suggestion) {
  const [now, then] = [from, to].map((line) => percent.format(line ?? 0));
  switch (kind) {
    case 'LOWER_THRESHOLD':
      return {
        title: `Comment without asking from ${then}, and not from ${now}?`,
        because: `People accepted the comments that CKA was at least ${then} sure of.`,
      };
    case 'RAISE_FLOOR':
      return {
        title: `Ignore everything below ${then}, and not below ${now}?`,
        because: `People rejected the comments that CKA was less than ${then} sure of.`,
      };
    case 'CHANGE_MODEL':
      return {
        title: 'Try another decision provider or model?',
        because: 'People linked mentions to real tickets that CKA could not name.',
      };
  }
}

function move({ kind, from, to }: Suggestion): Choice & { done: string } {
  const then = percent.format(to ?? 0);
  const ask = 'PUT /api/thresholds';
  return kind === 'LOWER_THRESHOLD'
    ? {
        ask,
        label: `Change threshold to ${then}`,
        means: `from the next meeting, CKA posts a comment by itself when it is at least ${then} sure, up to its limit for each meeting. Nothing is sent now, and what waits still waits. You can move it back under “How sure CKA must be”.`,
        body: { mention: to, from },
        done: `CKA comments by itself from ${then} now.`,
      }
    : {
        ask,
        label: `Change floor to ${then}`,
        means: `from the next meeting, nobody is shown what CKA is less than ${then} sure of. Nothing is sent now, and what waits still waits. You can move it back under “How sure CKA must be”.`,
        body: { mentionFloor: to, from },
        done: `CKA ignores everything below ${then} now.`,
      };
}
