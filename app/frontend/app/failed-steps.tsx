import { Age } from '../components/Age';
import { Answers, type Choice } from '../components/Answers';
import { type FailedStep, useMay } from '../lib/api';
import { useKept } from '../lib/use-kept';

/** What went wrong, and what doing it again costs. */
const STEPS: Record<string, { failed: string; again: string }> = {
  summarise: {
    failed: 'Its summary could not be written.',
    again:
      'sends the transcript to the AI model again, and may pay for another summary. If that works, CKA carries on with the meeting and looks for its tickets, which may be paid for too.',
  },
  knowledge: {
    failed: 'Its note could not be saved.',
    again: 'saves the note from the summary CKA already has. Then CKA looks for the meeting’s tickets, which may be paid for.',
  },
  action: {
    failed: 'CKA could not work out which tickets it was about.',
    again:
      'sends the transcript to the same provider again, and may pay for every question again. CKA may then comment on tickets by itself.',
  },
};
const OWN_RECORDS = { failed: 'CKA could not keep its own record of it.', again: 'costs nothing, and sends nothing to anybody.' };

/** What CKA_PROVIDER_DECISION calls it, and what a person would. */
const PROVIDERS: Record<string, string> = { jev: 'Jev', langchain4j: 'the AI model that writes the summaries' };

export function FailedSteps({ steps, refresh }: { steps: FailedStep[]; refresh: () => void }) {
  const kept = useKept(steps, ({ id }) => id);
  if (!kept.length) return <p className="muted">None.</p>;
  return kept.map(({ thing, gone }) => <Failed key={thing.id} step={thing} gone={gone} refresh={refresh} />);
}

function Failed({ step, gone, refresh }: { step: FailedStep; gone: boolean; refresh: () => void }) {
  const { id, meetingTitle, error, failedAt, state, switchTo, whyNotSwitch } = step;
  const { failed, again } = STEPS[step.step] ?? OWN_RECORDS;
  const may = useMay();
  const noNote = step.step === 'summarise' || step.step === 'knowledge';
  const say = ({ state }: FailedStep) => (state === 'DISMISSED' ? 'Dismissed.' : state === 'DONE' && 'Done.');

  const choices: Choice<FailedStep>[] = [];
  // CKA cannot do again what it cannot read.
  if (meetingTitle !== null) {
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
    means: `CKA gives this up. ${noNote ? 'The meeting has no note, so it goes back to “Stuck meetings”.' : 'Its note stays.'} This cannot be undone.`,
    say,
  });

  return (
    <article className="warning-box" aria-label={meetingTitle ?? 'Something CKA cannot read'}>
      <h3>{meetingTitle ?? 'Something CKA cannot read'}</h3>
      <p>
        {meetingTitle && failed} {error.replace(/\.?$/, '.')} <Age at={failedAt} />
      </p>
      {state === 'FAILED' && !gone && whyNotSwitch && may('POST /api/failed-steps/{id}/switch') && (
        <p className="muted small">Why you cannot switch provider: {whyNotSwitch}.</p>
      )}
      <Answers
        id={id}
        of={meetingTitle ?? 'something CKA cannot read'}
        choices={choices}
        became={
          gone
            ? 'This has gone from the list: it has worked, or somebody dismissed it.'
            : state === 'RETRYING' && 'CKA is trying again. Looking for tickets can take 25 minutes.'
        }
        refresh={refresh}
      />
    </article>
  );
}
