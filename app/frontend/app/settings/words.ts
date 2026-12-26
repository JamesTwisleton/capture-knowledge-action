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
const REPOSITORY = 'cka.workitem.github.repository';

/** Where a person can look at what a setting names, so that they need not trust an ID. */
export function linkTo(setting: string, value: string | null | undefined) {
  if (!value) return undefined;
  if (setting === FOLDER) return `https://drive.google.com/drive/folders/${encodeURIComponent(value)}`;
  if (setting === REPOSITORY) return `https://github.com/${value.split('/').map(encodeURIComponent).join('/')}`;
  return undefined;
}

const COMPANIES: Record<string, string> = { anthropic: 'Anthropic' };

export type Sentence = { about: string; text: string; link?: string };

/** What CKA does with these settings: what it reads, who gets it, and what it may do to a ticket. */
export function inWords(values: Values): Sentence[] {
  // "unknown" is a name in the settings file that CKA has no provider for, which works as little as none.
  const on = (capability: string) => !['none', 'unknown'].includes(values[`cka.provider.${capability}`] ?? 'none');
  const vendor = values['cka.llm.vendor'] ?? '';
  const ai = `${COMPANIES[vendor] ?? (vendor || 'an AI company')} (${values['cka.llm.model'] ?? 'model not known'})`;
  const folder = values[FOLDER];
  const repository = values[REPOSITORY];
  const sentences: Sentence[] = [
    on('capture')
      ? {
          about: 'Reads',
          text: `every new meeting in the Google Drive folder ${folder}.`,
          link: linkTo(FOLDER, folder),
        }
      : { about: 'Reads', text: 'no new meetings: capture is off.' },
    { about: 'Summaries', text: on('llm') ? `each meeting’s title, transcript and Gemini notes are sent to ${ai}.` : 'none are written, so no note is either.' },
  ];
  if (!on('workitem')) return [...sentences, { about: 'Tickets', text: 'none are read or changed.' }];
  const judge = values['cka.provider.decision'] === 'jev' ? 'Jev, a service of TypeSafe' : ai;
  const most = values['cka.decision.max-automatic-comments'];
  const phrase = values['cka.decision.trigger-phrase'] ?? '';
  // Said even while nothing new is proposed: a person may still accept a comment that waits.
  const each = `Each names the meeting and where its note is${
    values['cka.comment.include-excerpt'] === 'true' ? ', and quotes what was said' : ''
  }, for everybody who can read the ticket.`;
  return [
    ...sentences,
    { about: 'Tickets', text: `those of the GitHub repository ${repository}.`, link: linkTo(REPOSITORY, repository) },
    {
      about: 'Matching',
      text: on('decision')
        ? `what was said is sent to ${judge}, with the title and the start of the description of every open ticket.`
        : 'off, so CKA proposes nothing new.',
    },
    {
      about: 'Comments',
      text: `${on('decision') ? `up to ${most} for each meeting without asking anybody.` : 'only those that wait already, if a person accepts them.'} ${each}`,
    },
    {
      about: 'Closing',
      text: !on('decision')
        ? 'only what waits already, if a person accepts it.'
        : /[\p{L}\p{N}]/u.test(phrase) // CKA listens for the words, and not for the punctuation.
          ? `proposed when somebody says “${phrase}” and the ticket’s number. A person always decides.`
          : 'never, because there is no trigger phrase.',
    },
  ];
}
