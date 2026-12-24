import { useState } from 'react';
import { Age } from '../../components/Age';
import { Answers, type Choice } from '../../components/Answers';
import { Passage, percent } from '../../components/ProposalCard';
import { type Mention, request, type Ticket, useMay } from '../../lib/api';
import { useKept } from '../../lib/use-kept';

const LINK = 'POST /api/unmatched-mentions/{id}/link';

export function Unmatched({ mentions, refresh }: { mentions: Mention[]; refresh: () => void }) {
  const kept = useKept(mentions, ({ id }) => id);
  const tickets = useOpenTickets();
  if (!kept.length) return <p className="muted">None.</p>;
  return (
    <>
      <p className="muted">CKA thinks that a ticket was meant here, and cannot tell which. Leaving one alone is fine too.</p>
      {kept.map(({ thing, gone }) => (
        <Card key={thing.id} mention={thing} gone={gone} tickets={tickets} refresh={refresh} />
      ))}
    </>
  );
}

function Card({
  mention,
  gone,
  tickets,
  refresh,
}: {
  mention: Mention;
  gone: boolean;
  tickets: ReturnType<typeof useOpenTickets>;
  refresh: () => void;
}) {
  const { id, meetingTitle, excerpt, confidence, foundAt } = mention;
  const [ticket, setTicket] = useState('');
  const may = useMay();
  const from = meetingTitle ?? 'a meeting CKA could not record';
  const say = ({ state, workItemId, decidedBy }: Mention) => ({
    text:
      state === 'LINKED'
        ? `Linked to ticket ${workItemId} by ${decidedBy}. The comment is under “Done and rejected”, or under “Failed” with the reason.`
        : `Dismissed by ${decidedBy}.`,
  });

  const choices: Choice<Mention>[] = [
    {
      ask: 'POST /api/unmatched-mentions/{id}/dismiss',
      label: 'Dismiss',
      look: 'danger',
      means: 'no ticket was meant. Nothing is posted. This cannot be undone.',
      say,
    },
  ];
  if (tickets.open) {
    choices.unshift({
      ask: LINK,
      label: 'Link',
      look: 'primary',
      means:
        'CKA comments on the ticket at once, quoting this passage, unless it has commented there about this meeting. No AI model is asked. This cannot be undone.',
      body: { workItemId: ticket },
      disabled: !ticket,
      say,
    });
  }

  return (
    <article className="card proposal" aria-label={`Unmatched, from ${from}`}>
      <Passage text={excerpt} />
      <p>CKA is {percent.format(confidence)} sure that this is about a ticket.</p>
      <p className="p-meta">
        From {from}. Found <Age at={foundAt} />.
      </p>
      <Answers id={id} thing={mention} of={`from ${from}`} choices={choices} became={gone && 'This has been answered.'} refresh={refresh}>
        {may(LINK) && may('GET /api/work-items') && (
          <div className="choose">
            {tickets.open ? (
              <label>
                Which ticket was meant?
                <select value={ticket} onChange={(event) => setTicket(event.target.value)}>
                  <option value="">Choose one</option>
                  {tickets.open.map(({ id, title }) => (
                    <option key={id} value={id}>
                      {id}: {title}
                    </option>
                  ))}
                </select>
              </label>
            ) : (
              <button className="btn" onClick={tickets.read} disabled={tickets.reading}>
                {tickets.reading ? 'Reading the open tickets…' : 'Link to a ticket…'}
              </button>
            )}
            {tickets.problem && (
              <p role="alert" className="problem">
                {tickets.problem}
              </p>
            )}
          </div>
        )}
      </Answers>
    </article>
  );
}

/** Read when somebody wants to choose one, because each question reads every ticket from the ticket system. */
function useOpenTickets() {
  const [open, setOpen] = useState<Ticket[]>();
  const [reading, setReading] = useState(false);
  const [problem, setProblem] = useState<string>();
  const read = async () => {
    setReading(true);
    setProblem(undefined);
    try {
      setOpen(await request<Ticket[]>('/api/work-items', undefined, 60_000));
    } catch (e) {
      setProblem(`The open tickets could not be read. ${(e as Error).message}`);
    }
    setReading(false);
  };
  return { open, reading, problem, read };
}
