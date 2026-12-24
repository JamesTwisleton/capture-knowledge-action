'use client';

import { usePolled } from '../lib/api';

// An inline style, because T04's check reads the colour from the element to see that the states differ.
const COLOURS = { checking: '#fab219', connected: '#4ec24e', disconnected: '#e66767' };

/** Whether the back end answers. In the shell, so every page shows it. */
export function Connection() {
  const { data, problem } = usePolled<{ status: string }>('/actuator/health');
  const state = problem ? 'disconnected' : data ? 'connected' : 'checking';
  return (
    <p className="connection" role="status" data-connection-state={state} style={{ color: COLOURS[state] }}>
      {problem ?? (data ? 'Connected' : 'Connecting…')}
    </p>
  );
}
