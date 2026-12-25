import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import { open, seen, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const STATUS = JSON.parse(readFileSync('../backend/src/test/resources/api/status.json', 'utf8'));
const [MEETING] = JSON.parse(readFileSync('../backend/src/test/resources/api/meetings.json', 'utf8'));
const MEETINGS: object[] = Array.from({ length: 12 }, (_, i) => ({ ...MEETING, chainId: `${i}` }));

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date('2026-12-22T10:15:59Z') });
  await page.clock.pauseAt(new Date('2026-12-22T10:16:00Z'));
});

const demo = (page: Page) => page.getByRole('region', { name: 'Demo' });
const name = (page: Page) => demo(page).getByRole('textbox', { name: 'To confirm, type the demo’s GitHub repository, as owner/name' });
const button = (page: Page) => demo(page).getByRole('button', { name: 'Reset the demo' });

const demoMode = (page: Page, on = true) =>
  page.route(`${BACK_END}/api/status`, (route) => route.fulfill({ json: { ...STATUS, demo: on } }));

/** `answers` are given in turn. One that is a promise is waited for. */
async function backEnd(page: Page, ...answers: ({ status: number; json?: unknown } | 'lost' | Promise<unknown>)[]) {
  await demoMode(page);
  const sent: unknown[] = [];
  await page.route(`${BACK_END}/api/demo/reset`, async (route) => {
    if (route.request().method() === 'OPTIONS') return route.fallback();
    sent.push(route.request().postDataJSON());
    const answer = answers.shift() ?? { status: 204 };
    if (answer === 'lost') return route.abort();
    if (answer instanceof Promise) await answer;
    return route.fulfill(answer instanceof Promise ? { status: 204 } : answer);
  });
  return sent;
}

test('there is nothing about a demo, unless CKA is in demo mode', async ({ page }) => {
  await demoMode(page, false);
  await open(page, '/');
  await expect(page.getByRole('region', { name: 'Connections' }).getByRole('listitem')).not.toHaveCount(0);
  await expect(demo(page)).toHaveCount(0);
  await expect(page.getByRole('button', { name: /reset/i })).toHaveCount(0);

  await demoMode(page);
  await page.clock.runFor(3_000);
  await expect(button(page)).toBeVisible();
});

test('only somebody who may reset the demo has the button, and everybody is told that it is one', async ({ page }) => {
  await demoMode(page);
  await signedInAs(page, 'APPROVER');
  await open(page, '/');
  await expect(demo(page)).toContainText('This is the demo. The meetings called “Demo data: …” are invented');
  await expect(demo(page).getByRole('button')).toHaveCount(0);
  await expect(demo(page).getByRole('textbox')).toHaveCount(0);
});

test('it says what it deletes, and needs the repository’s name', async ({ page }) => {
  const sent = await backEnd(page);
  await open(page, '/');
  await expect(button(page)).toHaveAccessibleDescription(/puts its GitHub tickets back .* deletes CKA’s comments/);
  await expect(button(page)).toHaveAccessibleDescription(/deletes every meeting, decision and note here, and every change to the prompts and to how sure CKA must be/);
  await expect(button(page)).toHaveAccessibleDescription(/cannot be undone.*First move the recording out.*asks the AI/);
  for (const no of ['', ' ', 'cka-demo', 'pat/', '/cka-demo', 'pat/cka demo', 'https://github.com/pat/cka-demo']) {
    await name(page).fill(no);
    await expect(button(page)).toBeDisabled();
  }
  await name(page).press('Enter');
  expect(sent).toEqual([]);

  await name(page).fill(' pat/cka-demo ');
  await button(page).click();
  await expect(demo(page).getByRole('status')).toHaveText('Done. The demo is back as it was at the start. Reload the page to clear what was on it before.');
  await expect.poll(() => seen(demo(page).getByRole('status'))).toBe(true);
  expect(sent).toEqual([{ repository: 'pat/cka-demo' }]);
  await expect(name(page)).toHaveValue(''); // So that one more press does not do it again.
});

test('what became of it can be seen, wherever the page was when the button was pressed', async ({ page }) => {
  await backEnd(page);
  await open(page, '/');
  for (const under of [0, 40, 80, 120, 160]) {
    await name(page).fill('pat/cka-demo');
    await page.clock.runFor(600);
    // The line that will say it starts this far down the screen: under the bar at first.
    await demo(page).getByRole('status').evaluate((line, under) => window.scrollBy(0, line.getBoundingClientRect().top - under), under);
    await button(page).dispatchEvent('click');
    await expect(name(page)).toHaveValue('');
    await expect(demo(page).getByRole('status')).toContainText('Done.');
    expect(await seen(demo(page).getByRole('status')), `${under} points down`).toBe(true);
  }
});

for (const before of [0, 12]) {
  test(`it can be sent once at a time, and a minute is not too long, with ${before} meetings before`, async ({ page }) => {
    let done = () => {};
    const sent = await backEnd(page, new Promise<void>((resolve) => (done = resolve)));
    // The first reset starts with no meetings, and every one ends with the invented ones.
    let meetings = MEETINGS.slice(0, before);
    await page.route(`${BACK_END}/api/meetings?*`, (route) => route.fulfill({ json: meetings }));
    await open(page, '/');
    await name(page).fill('pat/cka-demo');
    await button(page).click();
    await expect(demo(page).getByRole('status')).toHaveText('Resetting. You can leave this page, and it will carry on. Wait two minutes before you reset again.');
    await expect(demo(page).getByRole('status')).toBeFocused();
    expect(await seen(demo(page).getByRole('status'))).toBe(true);
    await expect(button(page)).toHaveCount(0);
    await page.clock.runFor(120_000);
    await expect(demo(page).getByRole('status')).toContainText('Resetting.');
    done();
    meetings = MEETINGS;
    await expect(demo(page).getByRole('status')).toContainText('Done.');
    await page.clock.runFor(3_000);
    await expect(page.getByRole('region', { name: 'Meetings', exact: true }).getByRole('listitem')).toHaveCount(12);
    await expect.poll(() => seen(demo(page).getByRole('status'))).toBe(true);
    expect(sent).toHaveLength(1);
  });
}

test('a refusal says why, and keeps the name', async ({ page }) => {
  const detail = 'Demo reset refused, and nothing was changed: pat/cka-demo is not private.';
  await backEnd(page, { status: 409, json: { detail } });
  await page.route(`${BACK_END}/api/meetings?*`, (route) => route.fulfill({ json: MEETINGS }));
  await open(page, '/');
  await name(page).fill('pat/cka-demo');
  await button(page).click();
  await expect(demo(page).getByRole('alert')).toHaveText(detail);
  await expect.poll(() => seen(demo(page).getByRole('alert'))).toBe(true); // The form comes back, and must not push it off a phone's screen.
  await expect(name(page)).toHaveValue('pat/cka-demo');

  await page.clock.runFor(600);
  await button(page).click();
  await expect(demo(page).getByRole('status')).toContainText('Done.');
  await expect(demo(page).getByRole('alert')).toHaveCount(0);
});

for (const [how, answer, says] of [
  ['a lost one', 'lost', 'Cannot connect to the back end.'],
  ['one that never comes', new Promise(() => {}), 'The back end did not answer in time.'],
] as const) test(`no answer is not called a failure: ${how}`, async ({ page }) => {
  const sent = await backEnd(page, answer);
  await open(page, '/');
  await name(page).fill('pat/cka-demo');
  await button(page).click();
  if (answer !== 'lost') {
    await expect.poll(() => sent.length).toBe(1);
    await page.clock.runFor(10 * 60_000);
  }
  await expect(demo(page).getByRole('alert')).toHaveText(
    `${says} If the reset had started, it is still going. Wait two minutes before you reset again.`,
  );
});
