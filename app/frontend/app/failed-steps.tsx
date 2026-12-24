import { Age } from '../components/Age';
import { Answers, type Choice, FAILED_AGAIN, type Said } from '../components/Answers';
import { type FailedStep, useMay } from '../lib/api';
import { useKept } from '../lib/use-kept';

/** What follows once a meeting has its note. The decision provider may be another company than the summary's. */
const THEN_JUDGES =
  'Then CKA looks for the meeting’s tickets: that sends the transcript to the decision provider, may be paid for too, and may comment on tickets by itself.';

const NO_NOTE = 'The meeting has no note, so it goes back to “Stuck meetings”.';

/** What went wrong, what doing it again costs and sends, and what giving it up leaves. */
const STEPS: Record<string, { failed: string; again: string; givenUp: string }> = {
  summarise: {
    failed: 'Its summary could not be written.',
    again: `sends the transcript to the AI model again, and may pay for another summary. ${THEN_JUDGES}`,
    givenUp: NO_NOTE,
  },
  knowledge: {
    failed: 'Its note could not be saved.',
    again: `saves the note from the summary CKA already has. ${THEN_JUDGES}`,
    givenUp: NO_NOTE,
  },
  action: {
    failed: 'CKA could not work out which tickets it was about.',
    again:
      'sends the transcript to the provider CKA is set to use, and may pay for every question again. CKA may then comment on tickets by itself.',
    givenUp: 'Its note stays.',
  },
};
const OWN_RECORDS = {
  failed: 'CKA could not keep its own record of it.',
  again: 'costs nothing, and sends nothing to anybody.',
  givenUp: 'Its history stays incomplete, and a proposal may be missing from Triage.',
};
const RETRYING = 'CKA is trying again. Looking for tickets can take 25 minutes.';

/** What CKA_PROVIDER_DECISION calls it, and what a person would. */
const PROVIDERS: Record<string, string> = { jev: 'Jev', langchain4j: 'the AI model that writes the summaries' };

export function FailedSteps({ steps, refresh }: { steps: FailedStep[]; refresh: () => void }) {
  const kept = useKept(steps, ({ id }) => id);
  if (!kept.length) return <p className="muted">None.</p>;
  return kept.map(({ thing, gone }) => <Failed key={thing.id} step={thing} gone={gone} refresh={refresh} />);
}

function Failed({ step, gone, refresh }: { step: FailedStep; gone: boolean; refresh: () => void }) {
  const { id, chainId, meetingTitle, error, failedAt, state, switchTo, whyNotSwitch } = step;
  const { failed, again, givenUp } = STEPS[step.step] ?? OWN_RECORDS;
  const may = useMay();
  const name = meetingTitle ?? (chainId ? 'A meeting CKA could not record' : 'Something CKA cannot read');
  const say = ({ state }: FailedStep): Said => {
    if (state === 'FAILED') return { text: FAILED_AGAIN, buttons: 'now' };
    if (state === 'RETRYING') return { text: RETRYING, buttons: 'when the list is read' };
    return { text: state === 'DISMISSED' ? 'Dismissed.' : 'Done.' };
  };

  const choices: Choice<FailedStep>[] = [];
  if (chainId) {
    choices.push({ ask: 'POST /api/failed-steps/{id}/retry', label: 'Try again', means: again, say });
  }
  if (switchTo) {
    choices.push({
      ask: 'POST /api/failed-steps/{id}/switch',
      label: 'Switch provider',
      means: `sends this meeting’s transcript to ${PROVIDERS[switchTo] ?? switchTo}, which may be another company, and may pay for it. Only this once: the setting stays. CKA may then comment on tickets by itself.`,
      say,
    });
  }
  choices.push({
    ask: 'POST /api/failed-steps/{id}/dismiss',
    label: 'Dismiss',
    look: 'danger',
    means: `CKA gives this up. ${givenUp} This cannot be undone.`,
    say,
  });

  return (
    <article className="warning-box" aria-label={name}>
      <h3>{name}</h3>
      <p>
        {chainId && failed} {error.replace(/\.?$/, '.')} <Age at={failedAt} />
      </p>
      {state === 'FAILED' && !gone && whyNotSwitch && may('POST /api/failed-steps/{id}/switch') && (
        <p className="muted small">Why you cannot switch provider: {whyNotSwitch}.</p>
      )}
      <Answers
        id={id}
        thing={step}
        of={name}
        choices={choices}
        became={
          gone
            ? 'This has gone from the list: it has worked, or somebody dismissed it.'
            : state === 'RETRYING' && RETRYING
        }
        refresh={refresh}
      />
    </article>
  );
}
