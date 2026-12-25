'use client';

import { Age } from '../components/Age';
import { MeetingList } from '../components/MeetingList';
import { Section } from '../components/Section';
import { type FailedStep, type Status, type UnstoredCapture, usePolled } from '../lib/api';
import { DemoReset } from './demo-reset';
import { FailedSteps } from './failed-steps';
import { Providers } from './providers';
import { StuckMeetings } from './stuck-meetings';

export default function StatusPage() {
  const status = usePolled<Status>('/api/status');
  const unstored = usePolled<UnstoredCapture[]>('/api/captures/unstored');
  const failed = usePolled<FailedStep[]>('/api/failed-steps');
  return (
    <>
      <title>Status · CKA</title>
      <h1>Status</h1>
      {/* T03's check edits the words "What CKA is connected to" and waits for the change to be served. */}
      <p className="lede">What CKA is connected to, and whether meetings are getting through.</p>

      <Section title="Watching for meetings" polled={status}>
        {({ polling }) => (
          <p className="card">
            {!polling && 'No folder is being watched, so no new meeting will be captured.'}
            {polling && !polling.lastPolledAt && 'Starting: the folder has not been looked at yet.'}
            {polling?.lastPolledAt && (
              <>
                Last tried to look in the folder <Age at={polling.lastPolledAt} />. Meetings captured since CKA
                started: {polling.captured}.
              </>
            )}
          </p>
        )}
      </Section>

      <Section title="Stuck meetings" polled={unstored}>
        {(captures) => <StuckMeetings captures={captures} refresh={unstored.refresh} />}
      </Section>

      <Section title="Meetings CKA could not finish" polled={failed} arrives={(steps) => steps}>
        {(steps) => <FailedSteps steps={steps} refresh={failed.refresh} />}
      </Section>

      <Section title="Connections" polled={status}>
        {({ providers }) => <Providers providers={providers} />}
      </Section>

      {/* Above the meetings: they come back after a reset, and would push what it says off the screen. */}
      {status.data?.demo && (
        <section aria-label="Demo">
          <h2>Demo</h2>
          <DemoReset />
        </section>
      )}

      <MeetingList />
    </>
  );
}
