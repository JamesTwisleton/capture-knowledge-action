export type Values = Record<string, string | null | undefined>;

/** What a person calls each setting that can be proposed. Another is shown by its own name. */
const LABELS: Record<string, string> = {
  'cka.provider.capture': 'Where meetings come from',
  'cka.capture.google-drive.folder-id': 'Google Drive folder',
  'cka.provider.llm': 'What writes the summaries',
  'cka.llm.model': 'AI model',
  'cka.llm.max-tokens': 'Longest answer from the AI model, in tokens',
  'cka.llm.timeout-seconds': 'Seconds to wait for the AI model',
  'cka.provider.decision': 'What matches meetings to tickets',
  'cka.jev.model': 'Jev’s version',
  'cka.jev.timeout-seconds': 'Seconds to wait for Jev',
  'cka.provider.workitem': 'Where tickets are',
  'cka.workitem.github.repository': 'GitHub repository',
  'cka.comment.include-excerpt': 'Quote what was said in a comment',
  'cka.decision.trigger-phrase': 'Trigger phrase',
  'cka.decision.max-automatic-comments': 'Most automatic comments for one meeting',
};
export const label = (setting: string) => LABELS[setting] ?? setting;

export const FOLDER = 'cka.capture.google-drive.folder-id';
const COMPANIES: Record<string, string> = { anthropic: 'Anthropic' };

export type Sentence = { about: string; text: string; link?: string };

/** What CKA does with these settings: what it reads, who gets it, and what it may do to a ticket. */
export function inWords(values: Values): Sentence[] {
  const on = (capability: string) => (values[`cka.provider.${capability}`] ?? 'none') !== 'none';
  const vendor = values['cka.llm.vendor'] ?? '';
  const ai = `${COMPANIES[vendor] ?? (vendor || 'an AI company')} (${values['cka.llm.model'] ?? 'model not known'})`;
  const folder = values[FOLDER];
  const repository = values['cka.workitem.github.repository'];
  const sentences: Sentence[] = [
    on('capture')
      ? {
          about: 'Reads',
          text: `every new meeting in the Google Drive folder ${folder}.`,
          link: `https://drive.google.com/drive/folders/${encodeURIComponent(folder ?? '')}`,
        }
      : { about: 'Reads', text: 'no new meetings: capture is off.' },
    { about: 'Summaries', text: on('llm') ? `each transcript is sent to ${ai}.` : 'none are written, so no note is either.' },
  ];
  if (!on('workitem')) return [...sentences, { about: 'Tickets', text: 'none are read or changed.' }];
  const judge = values['cka.provider.decision'] === 'jev' ? 'Jev, a service of TypeSafe' : ai;
  const most = values['cka.decision.max-automatic-comments'];
  const quote = values['cka.comment.include-excerpt'] === 'true' ? ', and quotes what was said' : '';
  const phrase = values['cka.decision.trigger-phrase'];
  const tickets: Sentence[] = [
    ...sentences,
    {
      about: 'Tickets',
      text: `those of the GitHub repository ${repository}.`,
      link: `https://github.com/${(repository ?? '').split('/').map(encodeURIComponent).join('/')}`,
    },
  ];
  if (!on('decision')) return [...tickets, { about: 'Matching', text: 'off, so CKA neither comments on a ticket nor closes one.' }];
  return [
    ...tickets,
    { about: 'Matching', text: `what was said is sent to ${judge}, with the titles of the tickets.` },
    {
      about: 'Comments',
      text: `up to ${most} for each meeting without asking anybody. Each names the meeting and links to its note${quote}, for everybody who can read the ticket.`,
    },
    {
      about: 'Closing',
      text: phrase
        ? `proposed when somebody says “${phrase}” and the ticket’s number. A person always decides.`
        : 'never, because there is no trigger phrase.',
    },
  ];
}
