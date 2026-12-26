'use client';

import { Age } from '../../components/Age';
import { Section } from '../../components/Section';
import { type Configuration, type SettingsProposal, usePolled } from '../../lib/api';
import { InWords } from './in-words';
import { Propose } from './propose';
import { isOpen, outcome, Waiting } from './waiting';
import { label, type Values } from './words';

const valuesOf = ({ settings }: Configuration): Values => Object.fromEntries(settings.map(({ name, value }) => [name, value]));

export default function SettingsPage() {
  const configuration = usePolled<Configuration>('/api/configuration');
  const proposals = usePolled<SettingsProposal[]>('/api/configuration/proposals');
  const refresh = () => [configuration, proposals].forEach((list) => list.refresh());
  const inUse = configuration.data;

  return (
    <>
      <h1>Settings</h1>
      <p className="lede">What CKA reads, who gets it, and what it may do to a ticket. Nothing here changes until somebody approves it.</p>

      {/* Not before the settings are read, which the cards compare with. */}
      <Section title="Waiting for approval" polled={{ ...proposals, data: inUse && proposals.data, problem: proposals.problem ?? configuration.problem }}>
        {(list) => <Waiting proposals={list} values={valuesOf(inUse!)} stale={!!configuration.problem} refresh={refresh} />}
      </Section>

      <Section title="In use" polled={configuration}>
        {(now) => (
          <div className="card">
            <InWords values={valuesOf(now)} />
            <p className="muted small">
              Version {now.version}, from {now.approvedBy}, <Age at={now.since} />.
            </p>
          </div>
        )}
      </Section>

      <Section title="Propose a change" polled={configuration}>
        {({ settings }) => <Propose settings={settings} refresh={refresh} />}
      </Section>

      <Section title="Earlier proposals" polled={proposals}>
        {(list) => {
          const earlier = list.filter((proposal) => !isOpen(proposal));
          if (!earlier.length) return <p className="muted">None.</p>;
          return (
            <ul className="history">
              {earlier.map((proposal) => (
                <li key={proposal.id}>
                  <strong>Proposal {proposal.id}</strong>
                  <span>{proposal.changes.map(({ setting, to }) => `${label(setting)}: ${to || 'nothing'}`).join('. ')}.</span>
                  <span>{outcome(proposal)}</span>
                  <span className="muted small">
                    <Age at={proposal.decidedAt ?? proposal.proposedAt} />
                  </span>
                </li>
              ))}
            </ul>
          );
        }}
      </Section>
    </>
  );
}
