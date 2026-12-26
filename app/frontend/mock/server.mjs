// Stands in for the back end, so the screens can be built and tested without one:
//
//     npm run mock        serves the example JSON on http://localhost:8180
//
// It keeps nothing: a change is accepted, and the next answer is the same as before.
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';

const EXAMPLES = new URL('../../backend/src/test/resources/api/', import.meta.url);
const CHAIN = '01a29d20-56c0-7000-8000-000000000001';

// A screen that calls something new adds its line. A file name is a 200 with that JSON.
const ANSWERS = {
  'POST /logout': 204,
  'POST /api/demo/reset': 204,
  'GET /api/status': 'status.json',
  'GET /api/meetings': 'meetings.json',
  [`GET /api/meetings/${CHAIN}/note`]: 'note.json',
  [`GET /api/meetings/${CHAIN}/chain`]: 'chain.json',
  'GET /api/failed-steps': 'failed-steps.json',
  'GET /api/captures/unstored': 'unstored.json',
  'POST /api/captures/unstored/retry': 204,
  'GET /api/actions': 'actions.json',
  'POST /api/actions/accept': 'actions.json',
  'POST /api/actions/reject': 'actions.json',
  'GET /api/work-items': 'work-items.json',
  'GET /api/unmatched-mentions': 'unmatched-mentions.json',
  'GET /api/trust': 'trust.json',
  'GET /api/suggestions': 'suggestions.json',
  'GET /api/thresholds': 'thresholds.json',
  'GET /api/prompts': 'prompts.json',
  'PUT /api/thresholds': 'thresholds.json',
  'GET /api/configuration': 'configuration.json',
  'GET /api/configuration/proposals': 'configuration-proposals.json',
};

createServer(async (request, response) => {
  const { pathname, searchParams } = new URL(request.url, 'http://mock');
  // As the real one does, it lets only the front end's address read its answers.
  response.setHeader('Access-Control-Allow-Origin', process.env.FRONT_END ?? 'http://localhost:3100');
  response.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-CSRF-TOKEN');
  response.setHeader('Access-Control-Allow-Methods', 'GET, POST, PUT');
  response.setHeader('Access-Control-Allow-Credentials', 'true');
  if (request.method === 'OPTIONS') return response.writeHead(204).end();

  response.setHeader('Content-Type', 'application/json');
  if (pathname === '/actuator/health') return response.end('{"status":"UP"}');
  if (pathname === '/api/me') {
    const name = /JSESSIONID=(\w+)/.exec(request.headers.cookie)?.[1] ?? 'sam';
    const me = JSON.parse(await readFile(new URL('me.json', EXAMPLES)));
    return response.end(JSON.stringify({ ...me, name: `${name}@example.com` }));
  }
  if (request.method === 'POST' && pathname === '/api/prompts') {
    const [, saved] = JSON.parse(await readFile(new URL('prompts.json', EXAMPLES)));
    return response.writeHead(201).end(JSON.stringify(saved));
  }
  // One thing somebody retried, switched, dismissed or linked. The reply is that thing, unchanged.
  const one = request.method === 'POST' && /^(.*)\/(\d+)\/\w+$/.exec(pathname);
  if (one) {
    const things = JSON.parse(await readFile(new URL(ANSWERS[`GET ${one[1]}`], EXAMPLES)));
    return response.end(JSON.stringify(things.find(({ id }) => id === Number(one[2]))));
  }
  const answer = ANSWERS[`${request.method} ${pathname}`] ?? 404;
  if (typeof answer === 'number') return response.writeHead(answer).end();
  const example = await readFile(new URL(answer, EXAMPLES));
  const state = searchParams.get('state');
  response.end(state ? JSON.stringify(JSON.parse(example).filter((action) => action.state === state)) : example);
}).listen(8180, () => console.log('Mock back end on http://localhost:8180'));
