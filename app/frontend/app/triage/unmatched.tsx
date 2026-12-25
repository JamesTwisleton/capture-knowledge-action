import { useEffect, useMemo, useRef, useState } from 'react';
import { Age } from '../../components/Age';
import { Answers, type Choice } from '../../components/Answers';
import { Passage, percent } from '../../components/ProposalCard';
import { type Mention, request, type Ticket, useMay, useMe } from '../../lib/api';
import { useKept } from '../../lib/use-kept';

const LINK = 'POST /api/unmatched-mentions/{id}/link';

const outcome = ({ state, workItemId, decidedBy }: Mention) =>
  state === 'LINKED'
    ? `Linked to ticket ${workItemId} by ${decidedBy}. The comment is under “Done and rejected”, or under “Failed” with the reason.`
    : `Dismissed by ${decidedBy}.`;

/** @param mentions also those already answered, which say what became of a card that is still on the page */
export function Unmatched({ mentions, refresh }: { mentions: Mention[]; refresh: () => void }) {
  const open = useMemo(() => mentions.filter(({ state }) => state === 'OPEN'), [mentions]);
  const kept = useKept(open, ({ id }) => id);
  const tickets = useOpenTickets();
  if (!kept.length) return <p className="muted">None.</p>;
  return (
    <>
      <p className="muted">CKA thinks that a ticket was meant here, and cannot tell which. Leaving one alone is fine too.</p>
      {kept.map(({ thing, gone }) => {
        const now = mentions.find(({ id }) => id === thing.id);
        const became = gone && (now ? outcome(now) : 'This is no longer in the list. It may have been answered.');
        return <Card key={thing.id} mention={thing} became={became} tickets={tickets} refresh={refresh} />;
      })}
    </>
  );
}

function Card({
  mention,
  became,
  tickets,
  refresh,
}: {
  mention: Mention;
  became: string | false;
  tickets: ReturnType<typeof useOpenTickets>;
  refresh: () => void;
}) {
  const { id, meetingTitle, excerpt, confidence, foundAt } = mention;
  const [ticket, setTicket] = useState('');
  const select = useRef<HTMLSelectElement>(null);
  const may = useMay();
  const trialMode = useMe()?.trialMode;
  const from = meetingTitle ?? 'a meeting CKA could not record';
  const ask = tickets.reading ? 'Reading the open tickets…' : 'Link to a ticket…';
  useEffect(() => {
    // The button that asked has gone, and took the keyboard's place with it, unless that is on something that stays.
    if (tickets.askedOn === id && document.activeElement === document.body) select.current?.focus({ preventScroll: true });
  }, [tickets.open]);

  const choices: Choice[] = [
    {
      ask: 'POST /api/unmatched-mentions/{id}/dismiss',
      label: 'Dismiss',
      look: 'danger',
      means: 'no ticket was meant. Nothing is posted. This cannot be undone.',
    },
  ];
  if (tickets.open?.length) {
    choices.unshift({
      ask: LINK,
      label: 'Link',
      look: 'primary',
      means: trialMode
        ? 'CKA records your answer, and comments on nothing while trial mode is on. This cannot be undone.'
        : 'CKA comments on the ticket at once, with a link to the meeting’s note, unless it has commented there about this meeting. No AI model is asked. This cannot be undone.',
      body: { workItemId: ticket },
      disabled: !ticket,
    });
  }

  return (
    <article className="card proposal" aria-label={`Unmatched, from ${from}`}>
      <Passage text={excerpt} />
      <p>CKA is {percent.format(confidence)} sure that this is about a ticket.</p>
      <p className="p-meta">
        From {from}. Found <Age at={foundAt} />.
      </p>
      <Answers
        id={id}
        thing={mention}
        of={`from ${from}`}
        choices={choices}
        say={(reply) => ({ text: outcome(reply) })}
        became={became}
        refresh={refresh}
      >
        {may(LINK) && may('GET /api/work-items') && (
          <div className="choose">
            {tickets.open?.length ? (
              <label>
                Which ticket was meant?
                <select ref={select} value={ticket} onChange={(event) => setTicket(event.target.value)}>
                  <option value="">Choose one</option>
                  {tickets.open.map(({ id, title }) => (
                    <option key={id} value={id}>
                      {id}: {title}
                    </option>
                  ))}
                </select>
              </label>
            ) : (
              // Not disabled while it reads, which would lose the keyboard's place.
              <button className="btn" onClick={() => tickets.read(id)} aria-label={`${ask}: from ${from}`}>
                {ask}
              </button>
            )}
            {tickets.askedOn === id && tickets.problem && (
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
  const [askedOn, setAskedOn] = useState<number>(); // The last card, though the answer is for all of them.
  const [reading, setReading] = useState(false);
  const [problem, setProblem] = useState<string>();
  const read = async (card: number) => {
    setAskedOn(card);
    if (reading) return;
    setReading(true);
    setProblem(undefined);
    try {
      const answer = await request<Ticket[]>('/api/work-items', undefined, 60_000);
      setOpen(answer);
      if (!answer.length) setProblem('CKA found no open tickets.');
    } catch (e) {
      setProblem(`The open tickets could not be read. ${(e as Error).message}`);
    }
    setReading(false);
  };
  return { open, askedOn, reading, problem, read };
}
