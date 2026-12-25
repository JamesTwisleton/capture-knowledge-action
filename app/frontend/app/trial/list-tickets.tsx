import { useState } from 'react';
import { Answers } from '../../components/Answers';
import { type TrialMeeting, useMay } from '../../lib/api';

const LIST = 'POST /api/trial/meetings/{chainId}/tickets';

/** The blank list. It goes once somebody has filled it in, because by then they have seen CKA's answer. */
export function ListTickets({ meeting, refresh }: { meeting: TrialMeeting; refresh: () => void }) {
  const [text, setText] = useState('');
  const [none, setNone] = useState(false);
  const mayList = useMay()(LIST);
  const tickets = none ? [] : text.split(/[\s,;]+/).filter(Boolean);
  return (
    <Answers
      id={meeting.chainId}
      thing={meeting}
      of={meeting.title}
      choices={[
        {
          ask: LIST,
          label: 'Save the list',
          look: 'primary',
          means: 'your name is kept with it, and it cannot be changed, because you then see what CKA would have done.',
          body: { tickets },
          disabled: !none && !tickets.length,
        },
      ]}
      say={() => ({ text: 'Saved.' })}
      refresh={refresh}
    >
      {mayList && (
        <div className="choose">
          <label>
            Which tickets were discussed? Write their numbers, such as 142 and 151, with a space between.
            <input type="text" value={text} disabled={none} onChange={(event) => setText(event.target.value)} />
          </label>
          <label>
            <input type="checkbox" checked={none} onChange={(event) => setNone(event.target.checked)} /> No ticket was discussed
          </label>
        </div>
      )}
    </Answers>
  );
}
