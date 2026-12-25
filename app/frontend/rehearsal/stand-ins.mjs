// Plays Google, GitHub, Anthropic and TypeSafe for the rehearsal. CKA believes it is talking to the real ones,
// because Docker gives their names to this container and CKA is told to trust its certificate and no other.
//
//     node stand-ins.mjs <certificate folder> <meeting script>
//
// 443 is what CKA talks to. 4000 is for the rehearsal: pages to look at, and /drop and /take-out for the recording.
import { createServer as createHttps } from 'node:https';
import { createServer as createHttp } from 'node:http';
import { readFileSync } from 'node:fs';

const [certificates, script] = process.argv.slice(2);

// --- The meeting, as Meet and Gemini write it: one document, with the transcript below the notes.

const TITLE = 'Sprint Refinement started 2026/12/25 10:00 GMT';
const FOLDER = 'application/vnd.google-apps.folder';
const NOTES = 'Summary\nThe team agreed the next sprint: the scanner, deposit refunds, closed days and the safety notes.';

/** The dialogue of docs/prd/meeting-script.md, with a time where each part starts. */
function transcript(markdown) {
  const dialogue = markdown.split('\n## The script\n')[1].split('\n---\n')[0];
  return dialogue
    .replace(/^### (\d+):(\d+).*$/gm, (_, minutes, seconds) => `00:${minutes.padStart(2, '0')}:${seconds}`)
    .replace(/^\*\*([A-Z])([A-Z]+):\*\* /gm, (_, first, rest) => `${first}${rest.toLowerCase()}: `)
    .replace(/([^\n])\n(?!\n)/g, '$1 ') // The page wraps its lines. Meet does not.
    .replace(/\n{2,}/g, '\n')
    .trim();
}
const DOCUMENT = `${NOTES}\n${transcript(readFileSync(script, 'utf8'))}\n`;

const files = [
  { id: 'recording', name: `${TITLE} – Recording`, mimeType: 'video/mp4' },
  { id: 'notes', name: `${TITLE} – Notes by Gemini`, mimeType: 'application/vnd.google-apps.document' },
].map((file) => ({ ...file, webViewLink: `https://drive.google.com/file/d/${file.id}/view` }));
let dropped = false;

// --- What the models say. The scores are chosen here, so the rehearsal says nothing about a real model's judgement.

/** Each ticket, and the words that it is discussed in. From the table in docs/prd/meeting-script.md. */
const DISCUSSED = [
  ['23', '23, the barcode scanner', 0.97],
  ['26', '26, deposit refunds', 0.96],
  ['31', '31, the waiting list, with 32', 0.95],
  ['32', '31, the waiting list, with 32', 0.94],
  ['29', 'If you spell the tool wrong', 0.93],
  ['28', '28, the safety notes', 0.97],
  ['37', 'the reminder emails, the double ones', 0.95],
  ['34', "the double booking's done", 0.93],
  ['21', 'the photo thing', 0.74],
  ['20', 'the photo thing', 0.58],
];
const NOT_LISTED = [
  ['The council have had a ticket open', 0.81],
  ['What about 61', 0.77],
];
const ASKED_TO_CLOSE = [
  ['37', 'please close 37', 0.96],
  ['28', 'please close 28', 0.94],
];
const NO = 0.02;

function score(text, question) {
  if (question.startsWith('The people speaking in the text refer to')) {
    return NOT_LISTED.find(([words]) => text.includes(words))?.[1] ?? NO;
  }
  const number = question.match(/"number":"(\d+)"/)?.[1];
  const table = question.startsWith('The speaker asks') ? ASKED_TO_CLOSE : DISCUSSED;
  return table.find(([ticket, words]) => ticket === number && text.includes(words))?.[2] ?? NO;
}

const SUMMARY = `## Agreed for the next sprint

- **23**, the barcode scanner: three days. Cat stops it typing into the wrong box.
- **26**, deposit refunds: about three days, with a screen for a second card.
- **32**, closed days, before **31**, the waiting list, which builds on it.
- **28**, the safety notes: Ben starts on Monday.
- Search should put up with a spelling mistake.

## To follow up

- Cat needs an afternoon in the branch for 61.
- Somebody asked about the photo thing again. Ana will look for it.`;

const PAUSE = 12_000; // As long as a real summary might take, so that "not written yet" can be seen.
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// --- GitHub: one private repository, which numbers its issues and never uses a number twice.

const REPOSITORY = '/repos/acme/cka-demo';
const issues = [];
let comments = [];
let commentId = 0;
const shown = ({ labels, ...issue }) => ({
  ...issue,
  html_url: `https://github.com/acme/cka-demo/issues/${issue.number}`,
  labels: labels.map((name) => ({ name })),
});

function github(method, path, query, body, token) {
  if (token !== 'Bearer rehearsal-github') return [401, { message: 'Bad credentials' }];
  if (path === REPOSITORY) return [200, { private: true, topics: ['cka-demo-resettable'] }];
  const [, issue, rest] = path.match(new RegExp(`^${REPOSITORY}/issues(?:/(\\d+))?(/comments|/events)?$`)) ?? [];
  const about = issues[issue - 1];
  if (path === `${REPOSITORY}/issues` && method === 'GET') {
    const wanted = issues.filter(({ state }) => query.get('state') === 'all' || state === 'open');
    return [200, wanted.map(shown)];
  }
  if (path === `${REPOSITORY}/issues` && method === 'POST') {
    issues.push({ number: issues.length + 1, state: 'open', ...body });
    return [201, shown(issues.at(-1))];
  }
  if (about && !rest && method === 'GET') return [200, shown(about)];
  if (about && !rest && method === 'PATCH') return [200, shown(Object.assign(about, body))];
  if (about && rest === '/events') return [200, []];
  if (about && rest === '/comments' && method === 'GET') return [200, comments.filter((c) => c.issue === about.number)];
  if (about && rest === '/comments' && method === 'POST') {
    comments.push({ id: ++commentId, issue: about.number, body: body.body });
    return [201, comments.at(-1)];
  }
  if (path === `${REPOSITORY}/issues/comments`) return [200, comments];
  const deleted = path.match(new RegExp(`^${REPOSITORY}/issues/comments/(\\d+)$`))?.[1];
  if (deleted && method === 'DELETE') {
    comments = comments.filter(({ id }) => id !== Number(deleted));
    return [204];
  }
}

// --- Each service by the name CKA calls it.

const services = {
  'oauth2.googleapis.com': () => [200, { access_token: 'rehearsal', token_type: 'Bearer', expires_in: 3600 }],

  'www.googleapis.com': (method, path, query) => {
    if (path === '/drive/v3/files') {
      const inside = query.get('q');
      const listed = !dropped ? [] : inside.includes("'watched'") ? [{ id: 'meeting', name: TITLE, mimeType: FOLDER }] : files;
      return [200, { files: listed }];
    }
    if (path === '/drive/v3/files/watched') return [200, { id: 'watched', name: 'CKA demo' }];
    if (path === '/drive/v3/files/notes/export') return [200, DOCUMENT];
  },

  'api.anthropic.com': async (method, path, query, body) => {
    const ping = JSON.stringify(body.messages).length < 200;
    if (!ping) await wait(PAUSE);
    return [
      200,
      {
        id: 'msg_rehearsal',
        type: 'message',
        role: 'assistant',
        model: body.model,
        content: [{ type: 'text', text: ping ? 'pong' : SUMMARY }],
        stop_reason: 'end_turn',
        stop_sequence: null,
        usage: { input_tokens: 1, output_tokens: 1 },
      },
    ];
  },

  'api.typesafe.ai': (method, path, query, { model, state, questions }) => [
    200,
    {
      model,
      answers: Object.fromEntries(
        Object.entries(questions).map(([key, { instructions }]) => [key, { noul: score(state, instructions) }]),
      ),
      usage: { input_tokens: 1, output_tokens: 1 },
    },
  ],

  'api.github.com': github,
};

async function read(request) {
  let text = '';
  for await (const part of request) text += part;
  return request.headers['content-type']?.includes('json') && text ? JSON.parse(text) : {};
}

const tls = { cert: readFileSync(`${certificates}/cert.pem`), key: readFileSync(`${certificates}/key.pem`) };
createHttps(tls, async (request, response) => {
  const url = new URL(request.url, `https://${request.headers.host}`);
  const body = await read(request);
  const service = services[url.hostname];
  const [status, answer] = (await service?.(request.method, url.pathname, url.searchParams, body, request.headers.authorization)) ?? [
    404,
    { message: 'The rehearsal has no stand-in for this' },
  ];
  // Whatever nobody expected is in the log, or a beat would fail without a reason.
  if (status >= 400) console.log(`${status} ${request.method} ${url.hostname}${url.pathname}`);
  response.writeHead(status, { 'content-type': typeof answer === 'string' ? 'text/plain; charset=utf-8' : 'application/json' });
  response.end(typeof answer === 'string' || !answer ? answer : JSON.stringify(answer));
}).listen(443);

// --- Pages to look at.

const escaped = (text) => `${text}`.replace(/&/g, '&amp;').replace(/</g, '&lt;');
const page = (name, content) => `<!doctype html><meta charset="utf-8"><title>${name}</title><style>
  body { font: 16px/1.5 system-ui, sans-serif; margin: 0; color: #1f2328; }
  header { background: #fff3cd; border-bottom: 1px solid #d4a72c; padding: 12px 32px; }
  main { padding: 16px 32px; max-width: 860px; }
  li { padding: 6px 0; } .state { border-radius: 20px; color: #fff; padding: 4px 12px; }
  .open { background: #1a7f37; } .closed { background: #8250df; }
  article { border: 1px solid #d1d9e0; border-radius: 6px; margin: 16px 0; padding: 0 16px; }
</style><header><strong>A stand-in for ${name}</strong>, made for this rehearsal. Nothing here is real.</header><main>${content}</main>`;

const markdown = (text) =>
  escaped(text.replace(/<!--.*?-->/gs, '').trim())
    .replace(/`([^`]*)`/g, '<code>$1</code>')
    .replace(/\n\n/g, '<p>');

function issuePage(number) {
  const { title, state, body } = issues[number - 1];
  const about = comments.filter(({ issue }) => issue === number);
  return page(
    'GitHub',
    `<h1>${escaped(title)} #${number}</h1><span class="state ${state}">${state === 'open' ? 'Open' : 'Closed'}</span>
     <article><p>${markdown(body)}</article>${about.map(({ body }) => `<article><p>${markdown(body)}</article>`).join('')}
     <p>${about.length} ${about.length === 1 ? 'comment' : 'comments'}`,
  );
}

const pages = {
  '/drive': () => page('Google Drive', `<h1>CKA demo</h1><ul>${dropped ? files.map(({ name }) => `<li>${escaped(name)}`).join('') : '<li>This folder is empty.'}</ul>`),
  '/drop': () => ((dropped = true), 'Dropped'),
  '/take-out': () => ((dropped = false), 'Taken out'),
  '/state': () => JSON.stringify({ issues: issues.map(({ number, state }) => ({ number, state })), comments }),
};
createHttp((request, response) => {
  const number = request.url.match(/^\/issues\/(\d+)$/)?.[1];
  const answer = number ? issuePage(Number(number)) : pages[request.url]?.();
  response.writeHead(answer ? 200 : 404, { 'content-type': 'text/html; charset=utf-8' }).end(answer);
}).listen(4000, () => console.log('Ready'));
