import { expect, type Page, test } from '@playwright/test';
import { me, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const ME = `${BACK_END}/api/me`;
const RETRY = `${BACK_END}/api/captures/unstored/retry`;

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date('2026-12-22T10:05:59Z') });
  await page.clock.pauseAt(new Date('2026-12-22T10:06:00Z'));
  await page.route(`${BACK_END}/api/captures/unstored`, (route) =>
    route.fulfill({ json: [{ sourceId: 'google-drive:1', title: 'Stand-up', capturedAt: '2026-12-22T09:00:00Z' }] }),
  );
});

/** As the back end refuses: every question but the one that asks whether it is up. */
const refuse = (page: Page, status: number, path = '**') =>
  page.route(`${BACK_END}/api/${path}`, (route) =>
    route.request().method() === 'OPTIONS' ? route.continue() : route.fulfill({ status, body: '' }),
  );
const who = (page: Page) => page.locator('[data-signed-in-as]');
const tryAgain = (page: Page) =>
  page.getByRole('region', { name: 'Stuck meetings' }).getByRole('button', { name: 'Try again: Stand-up' });
const settle = (page: Page) => page.waitForTimeout(200);

test('somebody signed out is sent to the back end to sign in, and sees nothing else', async ({ page }) => {
  await refuse(page, 401);
  await page.goto('/');
  await expect(page.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', `${BACK_END}/login`);
  await expect(page.getByRole('main').getByText('Sign in to see this.')).toHaveCount(5);
  await expect(page.locator('[data-connection-state=connected]')).toBeVisible();
  await expect(page.getByRole('button')).toHaveCount(0);
  await expect(page.getByText('no longer signed in')).toHaveCount(0); // Nobody was.
});

test('when a session ends, what was on the page goes', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await expect(page.getByText('The model answered')).toBeVisible();

  await settle(page);
  await refuse(page, 401);
  await page.clock.runFor(3_000);
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  await expect(page.getByText('Stand-up')).toHaveCount(0);
  await expect(page.getByText('The model answered')).toHaveCount(0);
  await expect(page.getByText('pat@example.com')).toHaveCount(0);
});

for (const role of ['APPROVER', 'ADMINISTRATOR'] as const) {
  test(`somebody who is an ${role.toLowerCase()} can try a meeting again`, async ({ page }) => {
    await signedInAs(page, role);
    await page.goto('/');
    await expect(who(page)).toContainText(`pat@example.com (${role.toLowerCase()})`);
    await expect(tryAgain(page)).toBeVisible();
    await expect(page.getByText('An approver can')).toHaveCount(0);
  });
}

test('a viewer reads everything, has no button they cannot use, and is told who has', async ({ page }) => {
  await signedInAs(page, 'VIEWER');
  await page.goto('/');
  await expect(page.getByRole('region', { name: 'Stuck meetings' }).getByRole('heading', { name: 'Stand-up' })).toBeVisible();
  await expect(page.getByText('An approver can ask CKA to try again.')).toBeVisible();
  await expect(page.getByRole('button')).toHaveText(['Sign out']);
});

test('nothing is shown before the page knows who is asking, so no button comes or goes late', async ({ page }) => {
  let say = () => {};
  const held = new Promise<void>((resolve) => (say = resolve));
  await page.route(ME, async (route) => {
    await held;
    await route.fulfill({ json: me('VIEWER') });
  });
  const answered = page.waitForResponse(`${BACK_END}/api/captures/unstored`);
  await page.goto('/');
  await (await answered).finished();
  await settle(page);
  await expect(page.getByText('Loading…')).toHaveCount(5);
  say();
  await expect(page.getByText('An approver can ask CKA to try again.')).toBeVisible();
});

test('somebody without a role is told what to do about it', async ({ page }) => {
  await refuse(page, 403);
  await signedInAs(page, null);
  await page.goto('/');
  await expect(who(page)).toContainText('pat@example.com has not been given access yet. Ask your CKA administrator.');
  await expect(page.getByRole('main').getByText('Your access does not allow this.')).toHaveCount(5);
});

test('a change the back end refuses says so', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await refuse(page, 403, 'captures/unstored/retry');
  await page.goto('/');
  await tryAgain(page).click();
  await expect(page.getByRole('main').getByRole('alert')).toHaveText(
    'Your access does not allow this. Ask your CKA administrator.',
  );
  await expect(tryAgain(page)).toBeEnabled();
});

for (const [who, change] of [
  ['nobody', (page: Page) => refuse(page, 401)],
  ['somebody else', (page: Page) => signedInAs(page, 'APPROVER', 'kim@example.com')],
] as const) {
  test(`a change is not sent when ${who} is signed in by then, and the page says so`, async ({ page }) => {
    await signedInAs(page, 'APPROVER');
    const sent: string[] = [];
    page.on('request', (request) => request.url() === RETRY && sent.push(request.method()));
    await page.goto('/');
    await expect(tryAgain(page)).toBeVisible();
    await settle(page);
    await change(page);
    await tryAgain(page).click();
    const notSent = page.getByText('The last button pat@example.com pressed did nothing, because they were no longer signed in.');
    await expect(notSent).toBeVisible();
    await settle(page);
    expect(sent).toEqual([]);

    if (who === 'nobody') return expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
    await tryAgain(page).click();
    await expect.poll(() => sent).toContain('POST');
    await expect(notSent).toHaveCount(0);
  });
}

test('the session is sent to the back end, and a change also carries its token', async ({ page, context }) => {
  // The mock answers with the name in the cookie. Playwright does not report the cookies that WebKit sends.
  await context.addCookies([{ name: 'JSESSIONID', value: 'kim', url: BACK_END }]);
  await page.goto('/');
  await expect(who(page)).toContainText('kim@example.com');

  const changed = page.waitForRequest((request) => request.url() === RETRY && request.method() === 'POST');
  await tryAgain(page).click();
  expect((await changed).headers()['x-csrf-token']).toBe('example-token');
});

test('signing out ends the session at the back end, and leaves nothing on the page', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  const signedOut = page.waitForRequest(
    (request) => request.url() === `${BACK_END}/logout` && request.method() === 'POST',
  );
  await page.route(`${BACK_END}/logout`, async (route) => {
    if (route.request().method() === 'POST') await refuse(page, 401);
    await route.continue();
  });
  await page.getByRole('button', { name: 'Sign out' }).click();
  expect((await signedOut).headers()['x-csrf-token']).toBe('token of pat@example.com');
  // The clock is stopped, so no question asked on a timer can be what clears the page.
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  await expect(page.getByText('Stand-up')).toHaveCount(0);
});

test('signing out that fails does not say that it worked', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await page.route(`${BACK_END}/logout`, (route) => route.abort());
  const reloaded = page.waitForEvent('load');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await reloaded;
  await expect(who(page)).toContainText('pat@example.com');
});

test('signing out does not sign out somebody else who is here by then, and says so', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  const sent: string[] = [];
  page.on('request', (request) => request.url() === `${BACK_END}/logout` && sent.push(request.method()));
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await settle(page);
  await signedInAs(page, 'APPROVER', 'kim@example.com');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(who(page)).toContainText('kim@example.com');
  await settle(page);
  await expect(page.getByText('The last button pat@example.com pressed did nothing')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeEnabled();
  expect(sent).toEqual([]);
});

test('when somebody else signs in, in another window, the page is theirs', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await settle(page);
  await signedInAs(page, 'VIEWER', 'kim@example.com');
  await page.clock.runFor(3_000);
  await expect(who(page)).toContainText('kim@example.com (viewer)');
  await expect(page.getByText('An approver can ask CKA to try again.')).toBeVisible();
  await expect(tryAgain(page)).toHaveCount(0);
});

for (const [what, change] of [
  ['the session ends', (page: Page) => refuse(page, 401, 'me')],
  ['access is taken away', (page: Page) => signedInAs(page, null)],
  ['a colleague with the same role signs in', (page: Page) => signedInAs(page, 'APPROVER', 'kim@example.com')],
] as const) {
  test(`what was on the page goes when ${what}, even if nothing else is answered`, async ({ page }) => {
    await signedInAs(page, 'APPROVER');
    await page.goto('/');
    await expect(page.getByText('The model answered')).toBeVisible();
    await settle(page);
    await page.route(`${BACK_END}/api/**`, (route) => route.abort());
    await change(page);
    await page.clock.runFor(3_000);
    await expect(page.getByText('The model answered')).toHaveCount(0);
    await expect(tryAgain(page)).toHaveCount(0);
  });
}

test('a back end that cannot say who is asking is a problem, and is not asked without end', async ({ page }) => {
  await refuse(page, 500, 'me');
  let asked = 0;
  page.on('request', (request) => request.url() === ME && asked++);
  await page.goto('/');
  await expect(page.getByRole('main').getByText('The back end answered with an error (500).')).toHaveCount(5);
  await settle(page);
  expect(asked).toBeLessThanOrEqual(6); // The header's own question, and one for each of the page's.
});

test('signing out says that it is under way', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.route(`${BACK_END}/logout`, () => {});
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('button', { name: 'Signing out…' })).toBeDisabled();
});

for (const [because, words] of [
  ['IDLE', 'nobody used this page for 30 minutes'],
  ['LONGEST', 'a sign-in lasts 12 hours at most'],
  [undefined, 'Somebody may have signed out in another window'],
] as const) {
  test(`the page says why somebody was signed out: ${words}`, async ({ page }) => {
    const reason = page.getByRole('main').getByRole('alert');
    await signedInAs(page, 'APPROVER');
    await page.goto('/');
    await expect(tryAgain(page)).toBeVisible();
    await settle(page);
    await page.route(`${BACK_END}/api/**`, (route) => route.fulfill({ status: 401, json: { endedBecause: because } }));
    await page.clock.runFor(3_000);
    await expect(reason).toContainText(words);
    // Everything asked from now on is refused too, and must not change the reason.
    await page.clock.runFor(9_000);
    await settle(page);
    await expect(reason).toContainText(words);

    await page.unroute(`${BACK_END}/api/**`);
    await page.clock.runFor(3_000);
    await expect(tryAgain(page)).toBeVisible();
    await expect(reason).toHaveCount(0);
  });
}

const saysActive = (request: { headers(): Record<string, string> }) => 'x-person-active' in request.headers();

test('the back end is told when somebody touches the page, and not when the page refreshes itself', async ({ page }) => {
  const told: string[] = [];
  page.on('request', (request) => saysActive(request) && told.push(request.url()));
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await page.clock.runFor(9_000);
  await settle(page);
  expect(told).toEqual([]);

  // A finger that scrolls sends only the first of these, and a mouse only the second.
  for (const [i, touch] of ['pointerdown', 'wheel', 'click', 'keydown'].entries()) {
    await page.locator('body').dispatchEvent(touch);
    await page.clock.runFor(3_000);
    await expect.poll(() => told.length).toBe(i + 1);
    await page.clock.runFor(9_000);
    await settle(page);
    expect(told).toHaveLength(i + 1);
  }
});

test('a touch that the back end did not hear of is told again', async ({ page }) => {
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await settle(page);
  await page.route(`${BACK_END}/**`, (route) => route.abort());
  await page.keyboard.press('Shift');
  await page.clock.runFor(3_000);
  await expect(page.locator('[data-connection-state=disconnected]')).toBeVisible();
  await settle(page);

  await page.unroute(`${BACK_END}/**`);
  const told = page.waitForRequest(saysActive);
  await page.clock.runFor(3_000);
  await told;
});

test('a touch counts as the page is hidden, and not when it comes back', async ({ page }) => {
  const told: string[] = [];
  page.on('request', (request) => saysActive(request) && told.push(request.url()));
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await settle(page);
  const show = (hidden: boolean) =>
    page.evaluate((hidden) => {
      Object.defineProperty(document, 'hidden', { value: hidden, configurable: true });
      document.dispatchEvent(new Event('visibilitychange'));
    }, hidden);
  // Told as the page goes, or it would count for nothing.
  await page.keyboard.press('Control');
  await show(true);
  await expect.poll(() => told.length).toBe(1);

  await page.route(`${BACK_END}/**`, (route) => route.abort());
  await show(false);
  await page.keyboard.press('Control');
  await show(true);
  await settle(page);
  await page.unroute(`${BACK_END}/**`);
  told.length = 0;
  await page.clock.runFor(60_000);
  const asked = page.waitForRequest(ME);
  await show(false);
  await asked;
  await settle(page);
  expect(told).toEqual([]);
});

const endsSoon = (page: Page, endsBecause: string, secondsLeft: number) =>
  page.route(ME, (route) =>
    route.fulfill({ json: { ...me('APPROVER'), secondsLeft, endsBecause } }),
  );

test('somebody who has done nothing is warned first, and one press keeps them signed in', async ({ page }) => {
  if (page.viewportSize()!.width < 400) await page.setViewportSize({ width: 320, height: 568 }); // The smallest phone.
  await endsSoon(page, 'IDLE', 301);
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await expect(who(page)).toContainText('pat@example.com (approver)');
  await settle(page);
  const place = await tryAgain(page).boundingBox();
  await endsSoon(page, 'IDLE', 300);
  await page.clock.runFor(3_000);
  await expect(who(page).getByRole('alert')).toHaveText('Signing out in 5 min.');
  // One that moved could be pressed by mistake.
  expect(await tryAgain(page).boundingBox()).toEqual(place);

  await settle(page);
  await endsSoon(page, 'IDLE', 1800);
  const told = page.waitForRequest(saysActive);
  // The clock is stopped, so only the press can ask.
  await page.getByRole('button', { name: 'Stay signed in' }).click();
  await told;
  await expect(who(page).getByRole('alert')).toHaveCount(0);
  await expect(who(page).getByText('pat@example.com')).toBeFocused();
});

/** Signing in at the back end, which always returns to the first page. */
const signInPage = (page: Page) =>
  page.route(`${BACK_END}/login`, (route) =>
    route.fulfill({ contentType: 'text/html', body: '<a href="http://localhost:3100/">Now signed in</a>' }),
  );
const triage = (page: Page) => page.getByRole('heading', { name: 'Triage', level: 1 });

test('somebody near 12 hours can sign in again before it, and comes back to the page they were on', async ({ page }) => {
  await signInPage(page);
  await endsSoon(page, 'LONGEST', 61);
  await page.goto('/triage');
  await expect(who(page).getByRole('alert')).toHaveText('Signing out in 2 min.');
  await page.getByRole('link', { name: 'Sign in again' }).click();
  await page.getByRole('link', { name: 'Now signed in' }).click();
  await expect(triage(page)).toBeVisible();

  // Once only.
  await page.goto('/');
  await expect(tryAgain(page)).toBeVisible();
  await settle(page);
  await expect(page).toHaveURL('/');
});

test('somebody signed out comes back to the page they were on, unless they went elsewhere first', async ({ page }) => {
  await signInPage(page);
  await refuse(page, 401);
  await page.goto('/triage');
  await page.getByRole('link', { name: 'Sign in' }).click();
  await page.goto('/meetings');
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  await settle(page);
  await expect(page).toHaveURL('/meetings');
  await page.goto('/');
  await settle(page);
  await expect(page).toHaveURL('/');

  await page.goto('/triage');
  await page.getByRole('link', { name: 'Sign in' }).click();
  await page.getByRole('link', { name: 'Now signed in' }).click();
  await expect(page).toHaveURL('/triage');
});
