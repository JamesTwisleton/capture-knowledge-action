import { expect, type Locator, type Page, test } from '@playwright/test';
import { execSync } from 'node:child_process';
import { mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

/** The demo script's beats (docs/prd/demo-script.md), in order. Each needs the ones before it. */
test.describe.configure({ mode: 'serial' });

const STAND_INS = 'http://localhost:4000';
/** A file in app/. */
const at = (path: string) => join(__dirname, '../..', path);
const PICTURES = at('frontend/test-results/pictures');

let page: Page;
let pictures = 0;

/** On every picture of CKA, because one passed on alone would look like a real result. A stand-in's page says so itself. */
const STYLE = `
  [data-pictured]::before {
    content: 'Rehearsal: the meeting, the AI answers and the scores are made up.';
    display: block; padding: 8px 16px; margin-bottom: 8px; background: #fff3cd; color: #1f2328; font: 14px system-ui;
  }
  /* It stays at the top of the window, over what is pictured. */
  .appbar { position: static !important }`;

/** A picture of one part of the page, or of all of it. */
async function picture(name: string, of: Page | Locator = page) {
  const path = `${PICTURES}/${`${++pictures}`.padStart(2, '0')}-${name}.png`;
  if ('goto' in of && of !== page) {
    await of.screenshot({ path });
    return;
  }
  const pictured = 'goto' in of ? of.locator('body') : of;
  await pictured.evaluate((element) => element.setAttribute('data-pictured', ''));
  await ('goto' in of ? of.screenshot({ path, style: STYLE, fullPage: true }) : of.screenshot({ path, style: STYLE }));
  await pictured.evaluate((element) => element.removeAttribute('data-pictured'));
}

const part = (name: string) => page.getByRole('region', { name, exact: true });
const card = (name: string, where = 'Waiting for an answer') => part(where).getByRole('article', { name, exact: true });

/** A long passage is cut until somebody asks for the rest. */
async function showAll(where: string) {
  const more = part(where).getByRole('button', { name: 'Show more' });
  while (await more.count()) await more.first().click();
}

async function signIn() {
  await page.goto('/');
  await page.getByRole('link', { name: 'Sign in' }).click();
  await page.locator('input[name=username]').fill('local');
  await page.locator('input[name=password]').fill(readFileSync(at('data/secrets/cka.access.local-password'), 'utf8'));
  await page.locator('button[type=submit]').click();
  await expect(page.locator('[data-signed-in-as=local]')).toBeVisible();
}

/** What GitHub's stand-in holds. */
type GitHub = { issues: { number: number; state: string }[]; comments: { issue: number; body: string }[] };
const gitHub = async (): Promise<GitHub> => (await fetch(`${STAND_INS}/state`)).json();
const commentedOn = async () => [...new Set((await gitHub()).comments.map(({ issue }) => issue))].sort((a, b) => a - b);
const closed = async () => (await gitHub()).issues.filter(({ state }) => state === 'closed').map(({ number }) => number);

/** The way README's demo mode does it, as no page has a button for it yet. Once one does, press it here. */
const reset = () =>
  page.evaluate(async () => {
    const backEnd = 'http://localhost:8080';
    const me = await (await fetch(`${backEnd}/api/me`, { credentials: 'include' })).json();
    const answer = await fetch(`${backEnd}/api/demo/reset`, {
      method: 'POST',
      credentials: 'include',
      headers: { 'content-type': 'application/json', 'X-CSRF-TOKEN': me.csrfToken },
      body: JSON.stringify({ repository: 'acme/cka-demo' }),
    });
    return `${answer.status} ${await answer.text()}`;
  });

const useGitHubToken = (token: string) => {
  writeFileSync(at('data/secrets/cka.workitem.github.token'), token);
  execSync('docker compose restart backend && docker compose up -d --wait backend', { cwd: at(''), stdio: 'inherit' });
};

let closedInTheSeed: number[];

test.beforeAll(async ({ browser }) => {
  mkdirSync(PICTURES, { recursive: true });
  page = await (await browser.newContext()).newPage();
});

test.afterEach(async ({}, { status, expectedStatus }) => {
  if (status !== expectedStatus) await picture('FAILED', page.context().pages().at(-1));
});

test('0. Somebody signs in, and the demo is seeded', async () => {
  test.setTimeout(300_000);
  await signIn();
  expect(await reset(), 'the reset that seeds the demo').toBe('204 ');
  closedInTheSeed = await closed();
  expect((await gitHub()).issues).toHaveLength(40);
});

test('1. The recording is dropped into the watched folder', async () => {
  await page.goto('/');
  await expect(part('Watching for meetings')).toContainText('Meetings captured since CKA started: 0.');
  await picture('polling-and-nothing-found', part('Watching for meetings'));

  await fetch(`${STAND_INS}/drop`);
  const folder = await page.context().newPage();
  await folder.goto(`${STAND_INS}/drive`);
  await expect(folder.getByText('Notes by Gemini')).toBeVisible();
  await picture('recording-in-the-folder', folder);
  await folder.close();
});

const meeting = () => part('Meetings').getByRole('listitem').filter({ hasText: 'Sprint Refinement started' });

test('2. The interface shows that it is polling, and that it found something', async () => {
  await expect(part('Watching for meetings')).toContainText('Meetings captured since CKA started: 1.');
  await picture('polling-and-one-found', part('Watching for meetings'));
});

test('3. It is processing', async () => {
  await expect(meeting()).toContainText('Note not written yet');
  await picture('processing', meeting());
  await fetch(`${STAND_INS}/finish`);
});

test('4. The note is saved, and opens', async () => {
  await meeting().getByRole('link').click();
  await expect(part('Note')).toContainText('Agreed for the next sprint');
  await expect(part('Note')).toContainText('Is it recording?');
  const recording = part('Note').getByRole('link', { name: 'Recording' });
  await expect(recording).toHaveAttribute('href', 'https://drive.google.com/file/d/recording/view');
  await picture('note');

  const [file, ...others] = readdirSync(at('data/demo/vault')).filter((name) => name.startsWith('Sprint Refinement started'));
  expect(others).toEqual([]);
  expect(readFileSync(at(`data/demo/vault/${file}`), 'utf8')).toContain('https://drive.google.com/file/d/recording/view');
});

test('5. The triage list', async () => {
  await page.goto('/triage');
  // The order is the back end's. That these four are here, and no others, is what matters.
  await expect(part('Waiting for an answer').getByRole('article')).toHaveCount(4);
  for (const name of ['Close ticket 37', 'Close ticket 28', 'Comment on ticket 21', 'Comment on ticket 20']) {
    await expect(card(name)).toBeVisible();
  }
  await showAll('Waiting for an answer');
  await picture('triage-list', part('Waiting for an answer'));
  // Before anything is closed, because a closed ticket gets no comment.
  await expect.poll(commentedOn).toEqual([23, 26, 28, 29, 31, 32, 34, 37]);
});

test('6. Proposals are accepted, and the wrong one is rejected', async () => {
  await card('Close ticket 37').getByRole('button', { name: 'Accept' }).click();
  await expect(card('Close ticket 37').getByRole('status')).toHaveText('Ticket closed. Accepted by local.');
  await card('Close ticket 28').getByRole('button', { name: 'Reject' }).click();
  await expect(card('Close ticket 28').getByRole('status')).toHaveText('Rejected by local. Nothing was done to the ticket.');
  await card('Comment on ticket 20').getByRole('button', { name: 'Reject' }).click();
  await expect(card('Comment on ticket 20').getByRole('status')).toContainText('Rejected by local.');
  await picture('accepted-and-rejected', part('Waiting for an answer'));
});

test('7. The comments and the closed ticket are in GitHub', async () => {
  expect((await closed()).filter((ticket) => !closedInTheSeed.includes(ticket))).toEqual([37]);

  const gitHubPage = await page.context().newPage();
  await gitHubPage.goto(`${STAND_INS}/issues/37`);
  await expect(gitHubPage.getByText('Closed', { exact: true })).toBeVisible();
  await picture('github-closed-and-commented', gitHubPage);
  await gitHubPage.goto(`${STAND_INS}/issues/23`);
  await expect(gitHubPage.getByText('This item was discussed in')).toBeVisible();
  await picture('github-commented', gitHubPage);
  await gitHubPage.close();
});

test('8. The audit trail has the accept and the reject', async () => {
  await page.goto('/');
  await meeting().getByRole('link').click();
  const steps = part('What CKA did').getByRole('listitem');
  await expect(steps.filter({ hasText: 'Content captured' })).toHaveCount(1);
  for (const [answer, times] of [['Action accepted', 1], ['Action rejected', 2]] as const) {
    await expect(steps.filter({ hasText: answer }).filter({ hasText: 'Decided by local' })).toHaveCount(times);
  }
  await picture('audit-trail', part('What CKA did'));
});

const suggestion = () => part('Suggestions').getByRole('article', { name: 'Comment without asking from' });

test('9. One mention is linked, another dismissed, and a suggestion says how many decisions are behind it', async () => {
  await page.goto('/triage');
  const mentions = part('Unmatched mentions').getByRole('article');
  await expect(mentions).not.toHaveCount(0);
  await showAll('Unmatched mentions');
  const misheard = mentions.filter({ hasText: 'What about 61' });
  const lights = mentions.filter({ hasText: 'The council have had a ticket open' });
  await expect(misheard).toBeVisible();
  await expect(lights).toBeVisible();
  await picture('unmatched-mentions', part('Unmatched mentions'));

  await misheard.getByRole('button', { name: 'Link to a ticket…' }).click();
  await misheard.getByRole('combobox').selectOption('16');
  await misheard.getByRole('button', { name: 'Link' }).click();
  await expect(misheard.getByRole('status')).toContainText('Linked to ticket 16 by local.');
  await expect.poll(commentedOn).toContain(16);
  await lights.getByRole('button', { name: 'Dismiss' }).click();
  await expect(lights.getByRole('status')).toHaveText('Dismissed by local.');
  await picture('linked-and-dismissed', part('Unmatched mentions'));

  await expect(suggestion()).toContainText(/That is \d+ of \d+ decisions in \d+ days\./);
  await picture('suggestion', part('Suggestions'));
});

test('10. With a broken GitHub token, a failure is shown and can be tried again', async () => {
  test.setTimeout(600_000); // The back end starts twice.
  useGitHubToken('nonsense');
  await signIn();
  await expect(part('Connections').getByRole('listitem').filter({ hasText: 'GitHub answered 401' })).toContainText('Not working');
  await picture('github-not-working', part('Connections'));

  await page.goto('/triage');
  await card('Comment on ticket 21').getByRole('button', { name: 'Accept' }).click();
  const failed = card('Comment on ticket 21', 'Failed');
  await expect(failed).toContainText('Bad credentials');
  for (const name of ['Try again', 'Dismiss']) await expect(failed.getByRole('button', { name })).toBeVisible();
  await picture('failed', failed);

  useGitHubToken('rehearsal-github');
  await signIn();
  await page.goto('/triage');
  await failed.getByRole('button', { name: 'Try again' }).click();
  await expect(failed.getByRole('status')).toHaveText('Comment posted. Accepted by local.');
  await picture('tried-again', failed);
  // All that was accepted, and nothing that was rejected.
  expect(await commentedOn()).toEqual([16, 21, 23, 26, 28, 29, 31, 32, 34, 37]);
});

test('11. A reset puts everything back', async () => {
  test.setTimeout(300_000);
  await page.goto('/');

  expect(await reset(), 'CKA would only capture it again').toMatch(/^409 .*watched folder/);
  await fetch(`${STAND_INS}/take-out`);
  expect(await reset()).toBe('204 ');
  expect(await commentedOn()).toEqual([]);
  expect(await closed()).toEqual(closedInTheSeed);
  await expect(meeting()).toHaveCount(0);
  await expect(part('Meetings').getByRole('listitem').filter({ hasText: 'Demo data:' }).first()).toBeVisible();
  await picture('after-the-reset');
  await page.goto('/triage');
  await expect(part('Waiting for an answer')).toContainText('Nothing is waiting.');
  await expect(suggestion()).toBeVisible();
});
