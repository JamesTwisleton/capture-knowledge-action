import type { Step } from '../../../lib/api';

/** Every recorded step, oldest first. The details quote people and GitHub, so they are shown as text. */
export function History({ steps }: { steps: Step[] }) {
  return (
    <ol className="card steps">
      {steps.map((step, i) => (
        <li key={i}>
          <p>
            <strong>{words(step.step)}</strong>{' '}
            <time className="muted small" dateTime={step.recordedAt}>
              {new Date(step.recordedAt).toLocaleString()}
            </time>
          </p>
          <p>{step.detail}</p>
          <p className="muted small">{because(step)}</p>
        </li>
      ))}
    </ol>
  );
}

/** ACTION_PROPOSED is "Action proposed". */
const words = (step: string) => step[0] + step.slice(1).toLowerCase().replaceAll('_', ' ');

/** One decimal when there is one, or 89.6% would look as good as a line of 90%. */
const percent = (score: number) => `${Number((score * 100).toFixed(1))}%`;

/** Who or what decided, and on what score. */
function because({ step, decidedBy, provider, model, confidence, threshold, promptVersion }: Step) {
  return [
    decidedBy && `${step === 'READ_BY_ASSISTANT' ? 'Read' : 'Decided'} by ${decidedBy}`,
    confidence !== null && `Scored ${percent(confidence)}${threshold === null ? '' : `, against a line of ${percent(threshold)}`}`,
    provider && `Model: ${provider}/${model}`,
    promptVersion !== null && `Prompt version ${promptVersion}`,
  ]
    .filter(Boolean)
    .join(' · ');
}
