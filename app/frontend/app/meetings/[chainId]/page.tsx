'use client';

import Link from 'next/link';
import { useParams } from 'next/navigation';
import { Section } from '../../../components/Section';
import { type Note, type Step, usePolled } from '../../../lib/api';
import { History } from './history';
import { NoteText } from './note-text';

export default function MeetingPage() {
  const { chainId } = useParams<{ chainId: string }>();
  const note = usePolled<Note>(`/api/meetings/${chainId}/note`);
  const chain = usePolled<Step[]>(`/api/meetings/${chainId}/chain`);
  return (
    <>
      <title>{`${note.data?.title ?? 'Meeting'} · CKA`}</title>
      <p>
        <Link className="tap" href="/">All meetings</Link>
      </p>
      <h1>{note.data?.title ?? 'Meeting'}</h1>
      {/* The title was said before the name was known. */}
      <p role="status" className="only-heard">
        {note.data?.title}
      </p>
      <Section title="Note" polled={note}>
        {({ title, markdown }) => <NoteText title={title} markdown={markdown} />}
      </Section>
      <Section title="What CKA did" polled={chain}>
        {(steps) => <History steps={steps} />}
      </Section>
    </>
  );
}
