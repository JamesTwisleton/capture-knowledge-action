import { expect, type Page, test } from '@playwright/test';

const BACK_END = 'http://localhost:8180';
const STATUS = `${BACK_END}/api/status`;
const UNSTORED = `${BACK_END}/api/captures/unstored`;

/** Half a minute after the example's last poll, so its times mean the same whenever this runs. */
const NOW = new Date('2026-12-22T10:06:00Z');

// Stopped, so that the page's timers fire only when a test calls runFor.
test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name });
const provider = (page: Page, name: string) =>
  section(page, 'Connections').getByRole('listitem').filter({ hasText: name });
const answer = (page: Page, url: string, json: unknown) => page.route(url, (route) => route.fulfill({ json }));
const stopBackEnd = (page: Page) => page.route(`${BACK_END}/**`, (route) => route.abort());
const connection = (page: Page) => page.locator('[data-connection-state]');

/** Opens the page and waits until every question has its first answer. */
async function open(page: Page) {
  await page.goto('/');
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'connected');
  await expect(page.getByText('Loading…')).toHaveCount(0);
  await settle(page);
}

/** Lets answers reach the page and requests reach the test, before counting them or moving the clock. */
const settle = (page: Page) => page.waitForTimeout(200);

/** What the page asked for from now on. */
function countAsks(page: Page, url: string) {
  const asked: string[] = [];
  page.on('request', (request) => {
    if (request.url() === url) asked.push(request.method());
  });
  return asked;
}

test('shows each connection, and when it was checked', async ({ page }) => {
  await page.goto('/');
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'connected');
  await expect(provider(page, 'Summaries')).toContainText(/Working.*The model answered.*Checked 1 minute ago/);
  await expect(provider(page, 'Tickets')).toContainText(/Not working.*GitHub answered 502.*Checked 1 minute ago/);
  await expect(provider(page, 'Ticket matching')).toContainText('Off');
  await expect(section(page, 'Connections').getByRole('listitem')).toHaveCount(7);
  await expect(page.getByRole('link', { name: 'Status' })).toHaveAttribute('aria-current', 'page');
});

test('an hour-old answer says so, and one never checked is not called a fault', async ({ page }) => {
  await answer(page, STATUS, {
    polling: null,
    providers: [
      { capability: 'llm', state: 'UP', detail: 'The model answered', checkedAt: '2026-12-22T09:05:00Z' },
      { capability: 'decision', state: 'DOWN', detail: 'Not checked yet', checkedAt: null },
    ],
  });
  await page.goto('/');
  await expect(provider(page, 'Summaries')).toContainText('Checked 1 hour ago');
  await expect(provider(page, 'Ticket matching')).toContainText('Not checked yet');
  await expect(provider(page, 'Ticket matching')).not.toContainText('Not working');
});

test('says whether the folder is being watched', async ({ page }) => {
  const watching = section(page, 'Watching for meetings');
  await page.goto('/');
  await expect(watching).toContainText('Last tried to look in the folder just now');
  await expect(watching).toContainText('Meetings captured since CKA started: 2');

  await answer(page, STATUS, { polling: { polls: 0, captured: 0, lastPolledAt: null }, providers: [] });
  await page.reload();
  await expect(watching).toContainText('has not been looked at yet');

  await answer(page, STATUS, { polling: null, providers: [] });
  await page.reload();
  await expect(watching).toContainText('No folder is being watched');
});

test('says it is loading until there is an answer', async ({ page }) => {
  let answerNow = () => {};
  const held = new Promise<void>((resolve) => (answerNow = resolve));
  await page.route(`${BACK_END}/**`, async (route) => {
    await held;
    await route.continue();
  });
  await page.goto('/');
  await expect(page.getByText('Loading…')).toHaveCount(5);
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'checking');
  answerNow();
  await expect(page.getByText('Loading…')).toHaveCount(0);
});

test('a meeting is stuck after 10 minutes, and not before', async ({ page }) => {
  await answer(page, UNSTORED, [
    { sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:55:59Z' },
    { sourceId: 'google-drive:2', title: 'Retrospective', capturedAt: '2026-12-22T09:56:01Z' },
  ]);
  await page.goto('/');
  const stuck = section(page, 'Stuck meetings');
  await expect(stuck.getByRole('heading', { name: 'Stand-up' })).toBeVisible();
  await expect(stuck).toContainText('Captured 10 minutes ago');
  await expect(stuck).toContainText('Trying again pays for another summary');
  await expect(stuck).toContainText('Captured in the last 10 minutes, with no note yet: 1');
  await expect(stuck).not.toContainText('Retrospective');

  await page.clock.runFor(4_000);
  await expect(stuck.getByRole('heading', { name: 'Retrospective' })).toBeVisible();
});

test('says so when nothing is stuck', async ({ page }) => {
  await answer(page, UNSTORED, []);
  await page.goto('/');
  await expect(section(page, 'Stuck meetings')).toContainText('None.');
});

test('trying again asks once for that meeting, and it leaves the list', async ({ page }) => {
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Budget / 2027?', capturedAt: '2026-12-22T09:00:00Z' }]);
  await page.goto('/');

  const sent: unknown[] = [];
  let answerNow = () => {};
  const held = new Promise<void>((resolve) => (answerNow = resolve));
  await page.route(`${UNSTORED}/retry`, async (route) => {
    // The browser asks leave first, because the front end and the back end have different addresses.
    if (route.request().method() === 'OPTIONS') return route.continue();
    sent.push(route.request().postDataJSON());
    await held;
    await route.continue();
  });
  const button = section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Budget / 2027?' });
  await button.click();
  await expect(button).toBeDisabled();
  await button.press('Enter'); // It is still there for the keyboard, and does nothing.

  let showList = () => {};
  const listHeld = new Promise<void>((resolve) => (showList = resolve));
  await page.route(UNSTORED, async (route) => {
    await listHeld;
    await route.fulfill({ json: [] });
  });
  answerNow();
  await expect(section(page, 'Stuck meetings').getByRole('status').filter({ hasText: 'Asked for Budget / 2027?.' })).toBeVisible();
  await expect(button).toBeDisabled();
  showList();
  await expect(section(page, 'Stuck meetings')).toContainText('None.');
  await page.clock.runFor(60_000);
  await expect(page.getByText('Asked for')).toHaveCount(0);
  expect(sent).toEqual([{ sourceId: 'google-drive:1' }]);
});

test('a meeting stuck a second time can be tried again', async ({ page }) => {
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T08:00:00Z' }]);
  await open(page);
  const button = section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' });
  await button.click();
  await expect(page.getByText('Asked for Stand-up')).toBeVisible();
  await expect(button).toBeDisabled();

  // Captured again while nobody was looking, so the page never saw the list without it.
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }]);
  await settle(page);
  await page.clock.runFor(3_000);
  await expect(button).toBeEnabled();
});

test('each retry is announced for a minute, whatever was asked for before', async ({ page }) => {
  await answer(page, UNSTORED, [
    { sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' },
    { sourceId: 'google-drive:2', title: 'Retrospective', capturedAt: '2026-12-22T09:00:00Z' },
  ]);
  await open(page);
  await section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' }).click();
  await expect(page.getByText('Asked for Stand-up')).toBeVisible();
  await page.clock.runFor(55_000);
  await section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Retrospective' }).click();
  await expect(page.getByText('Asked for Retrospective')).toBeVisible();
  await page.clock.runFor(50_000);
  await expect(page.getByText('Asked for Retrospective')).toBeVisible();
});

test('a retry with no answer fails after 10 seconds, and trying again clears the message', async ({ page }) => {
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }]);
  await page.route(`${UNSTORED}/retry`, () => {});
  await open(page);
  const button = section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' });
  await button.click();
  await expect(button).toBeDisabled();
  await settle(page); // It asks who is signed in first.
  await page.clock.runFor(10_000);
  await expect(section(page, 'Stuck meetings').getByRole('alert')).toHaveText('The back end did not answer in time.');
  await button.click();
  await expect(section(page, 'Stuck meetings').getByRole('alert')).toHaveCount(0);
});

test('Enter that is held down presses once', async ({ page }) => {
  let sent = 0;
  await page.route(`${UNSTORED}/retry`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    sent++;
    return route.fulfill({ status: 500, json: { detail: 'The disk is full' } });
  });
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }]);
  await open(page);
  await section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' }).focus();
  await page.keyboard.down('Enter');
  await expect(section(page, 'Stuck meetings').getByRole('alert')).toHaveText('The disk is full');
  for (let i = 0; i < 5; i++) {
    await page.keyboard.down('Enter');
    await page.waitForTimeout(50);
  }
  expect(sent).toBe(1);
  await page.keyboard.up('Enter');
  await page.keyboard.press('Enter');
  await expect.poll(() => sent).toBe(2);
});

test('a retry that fails says why, and can be tried again', async ({ page }) => {
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }]);
  await page.route(`${UNSTORED}/retry`, (route) =>
    route.fulfill({ status: 503, contentType: 'application/problem+json', json: { detail: 'The database is busy' } }),
  );
  await page.goto('/');
  const button = section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' });
  await expect(button).toBeVisible();
  const asked = countAsks(page, UNSTORED);
  await button.click();
  await expect(section(page, 'Stuck meetings').getByRole('alert')).toHaveText('The database is busy');
  // The retry may have worked all the same.
  await expect.poll(() => asked.length).toBe(1);
  await expect(button).toBeEnabled();
});

test('a back end that stops leaves the last answer, says so, and recovers', async ({ page }) => {
  await open(page);

  await stopBackEnd(page);
  await page.clock.runFor(3_000);
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'disconnected');
  await expect(connection(page)).toHaveText('Cannot connect to the back end.');
  await expect(section(page, 'Connections')).toContainText('This is the last answer it gave');
  await expect(provider(page, 'Summaries')).toBeVisible();

  await page.unroute(`${BACK_END}/**`);
  await page.clock.runFor(3_000);
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'connected');
  await expect(section(page, 'Connections')).not.toContainText('Cannot connect');
});

test('a back end that was never there does not leave the page loading', async ({ page }) => {
  await stopBackEnd(page);
  await page.goto('/');
  await expect(section(page, 'Connections')).toContainText('Cannot connect to the back end.');
  await expect(page.getByText('Loading…')).toHaveCount(0);
});

test('a back end that hangs counts as gone after 10 seconds', async ({ page }) => {
  await page.route(`${BACK_END}/actuator/health`, () => {});
  const asked = countAsks(page, `${BACK_END}/actuator/health`);
  await page.goto('/');
  await expect.poll(() => asked.length).toBe(1);
  await page.clock.runFor(9_000);
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'checking');
  await page.clock.runFor(1_000);
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'disconnected');
});

test('a back end that answers but is unwell is not called unreachable', async ({ page }) => {
  await page.route(`${BACK_END}/actuator/health`, (route) => route.fulfill({ status: 503, json: { status: 'DOWN' } }));
  await page.goto('/');
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'disconnected');
  await expect(connection(page)).toHaveText('The back end answered with an error (503).');
});

test('a page that is refused says so, while the back end is still connected', async ({ page }) => {
  await page.route(STATUS, (route) => route.fulfill({ status: 500, json: { status: 500, error: 'Internal Server Error' } }));
  await page.goto('/');
  await expect(section(page, 'Connections')).toContainText('The back end answered with an error (500).');
  await expect(connection(page)).toHaveAttribute('data-connection-state', 'connected');
  await expect(section(page, 'Stuck meetings')).toContainText('Captured in the last 10 minutes, with no note yet: 1');
});

test('asks every 3 seconds, stops while hidden, and asks at once on return', async ({ page }) => {
  await open(page);
  const asked = countAsks(page, STATUS);
  await page.clock.runFor(3_000);
  await expect.poll(() => asked.length).toBe(1);

  await settle(page); // The answer has to be in first, or there is no timer to stop.
  await setHidden(page, true);
  await settle(page);
  await page.clock.runFor(60_000);
  await settle(page);
  expect(asked.length).toBe(1);

  await setHidden(page, false);
  await expect.poll(() => asked.length).toBe(2);
});

test('ages are right on return, before a slow answer arrives', async ({ page }) => {
  await page.goto('/');
  const watching = section(page, 'Watching for meetings');
  await expect(watching).toContainText('just now');
  await setHidden(page, true);
  await page.clock.runFor(3_600_000);
  await page.route(`${BACK_END}/**`, () => {});
  await setHidden(page, false);
  await expect(watching).toContainText('1 hour ago');
});

test('an answer that is not JSON is a problem, and does not replace the last one', async ({ page }) => {
  await open(page);
  await page.route(STATUS, (route) => route.fulfill({ contentType: 'text/html', body: '<h1>Router</h1>' }));
  await page.clock.runFor(3_000);
  await expect(section(page, 'Connections')).toContainText('The back end gave an unreadable answer.');
  await expect(provider(page, 'Summaries')).toBeVisible();
});

test('asking early replaces the next question, and does not add one', async ({ page }) => {
  await open(page);
  const asked = countAsks(page, STATUS);
  const early = page.waitForResponse(STATUS);
  await setHidden(page, false);
  await (await early).finished();
  await settle(page);
  await page.clock.runFor(3_000);
  await settle(page);
  expect(asked.length).toBe(2);
});

test('hiding the tab while an answer is on its way stops the asking too', async ({ page }) => {
  const { release } = await holdFirst(page);
  const asked = countAsks(page, STATUS);
  await page.goto('/');
  await expect.poll(() => asked.length).toBe(1);
  await setHidden(page, true);
  release();
  await expect(provider(page, 'First answer')).toBeVisible();
  await settle(page);
  await page.clock.runFor(60_000);
  await settle(page);
  expect(asked.length).toBe(1);
});

test('an answer that arrives after a newer one is ignored', async ({ page }) => {
  const { release } = await holdFirst(page);
  const asked = countAsks(page, STATUS);
  await page.goto('/');
  await expect.poll(() => asked.length).toBe(1);
  await setHidden(page, false);
  await expect(provider(page, 'Later answer')).toBeVisible();
  const late = page.waitForResponse(STATUS);
  release();
  await (await late).finished();
  await settle(page);
  await expect(provider(page, 'Later answer')).toBeVisible();
});

/** Holds back the first answer to the status question, until released. Later ones are answered at once. */
async function holdFirst(page: Page) {
  let release = () => {};
  const held = new Promise<void>((resolve) => (release = resolve));
  let first = true;
  await page.route(STATUS, async (route) => {
    const detail = first ? 'First answer' : 'Later answer';
    if (first) {
      first = false;
      await held;
    }
    await route.fulfill({
      json: { polling: null, providers: [{ capability: 'llm', state: 'UP', detail, checkedAt: NOW.toISOString() }] },
    });
  });
  return { release };
}

/** Headless browsers never hide a tab, so this says what a browser says when one is hidden. */
const setHidden = (page: Page, hidden: boolean) =>
  page.evaluate((hidden) => {
    Object.defineProperty(document, 'hidden', { value: hidden, configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
  }, hidden);

test("words from a meeting or a provider are shown, never run", async ({ page }) => {
  const attack = '<img src=x onerror="document.title=1"><b>Stand-up</b>';
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: attack, capturedAt: '2026-12-22T09:00:00Z' }]);
  await answer(page, STATUS, {
    polling: null,
    providers: [{ capability: 'llm', state: 'DOWN', detail: attack, checkedAt: '2026-12-22T10:05:00Z' }],
  });
  await page.goto('/');
  await expect(page.getByRole('heading', { name: attack })).toBeVisible();
  await expect(provider(page, 'Summaries')).toContainText(attack);
  await expect(page.locator('main img, main b')).toHaveCount(0);
});

test('nothing is wider than the screen, and a finger can hit the button', async ({ page, isMobile }) => {
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'x'.repeat(300), capturedAt: '2026-12-22T09:00:00Z' }]);
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'xxx' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  const button = await section(page, 'Stuck meetings').getByRole('button', { name: 'Try again' }).boundingBox();
  if (isMobile) expect(button?.height).toBeGreaterThanOrEqual(44);
});

test('a stuck meeting can be tried again from the keyboard', async ({ page, isMobile }) => {
  test.skip(isMobile, 'Tab does not reach links and buttons in Safari unless a setting is changed');
  await answer(page, UNSTORED, [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }]);
  await page.goto('/');
  const button = section(page, 'Stuck meetings').getByRole('button', { name: 'Try again: Stand-up' });
  await expect(button).toBeVisible();
  const asked = countAsks(page, `${UNSTORED}/retry`);

  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Status' })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Triage' })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Prompts' })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(button).toBeFocused();
  await expect(button).toHaveCSS('outline-style', 'solid');
  await page.keyboard.press('Enter');
  await expect.poll(() => asked).toContain('POST');
});
