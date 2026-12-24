'use client';

import { usePolled } from '../lib/api';

// Colour and label live together, so there is one place to change either. The colour is an inline
// style because T04's check reads it from the element, to see that the two states differ.
const PRESENTATION = {
  checking: { label: 'Connecting…', colour: '#fab219' },
  connected: { label: 'Connected', colour: '#4ec24e' },
  disconnected: { label: 'Cannot connect', colour: '#e66767' },
} as const;

/** Whether the back end answers. In the shell, so every page shows it. */
export function Connection() {
  const { data, problem } = usePolled<{ status: string }>('/actuator/health');
  const state = problem ? 'disconnected' : data ? 'connected' : 'checking';
  const { label, colour } = PRESENTATION[state];
  return (
    <p className="connection" role="status" data-connection-state={state} style={{ color: colour }}>
      {label}
    </p>
  );
}
