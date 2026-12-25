import { expect, type Page, test } from '@playwright/test';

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

type Role = 'VIEWER' | 'APPROVER' | 'ADMINISTRATOR' | null;

const signedInAs = (page: Page, role: Role, name = 'pat@example.com') =>
  page.route(ME, (route) => route.fulfill({ json: { name, role, csrfToken: `token of ${name}` } }));
/** As the back end refuses: every question but the one that asks whether it is up. */
const refuse = (page: Page, status: number, path = '**') =>
  page.route(`${BACK_END}/api/${path}`, (route) =>
    route.request().method() === 'OPTIONS' ? route.continue() : route.fulfill({ status, body: '' }),
  );
const who = (page: Page) => page.locator('[data-signed-in-as]');
const tryAgain = (page: Page) => page.getByRole('button', { name: 'Try again: Stand-up' });
const settle = (page: Page) => page.waitForTimeout(200);

test('somebody signed out is sent to the back end to sign in, and sees nothing else', async ({ page }) => {
  await refuse(page, 401);
  await page.goto('/');
  await expect(page.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', `${BACK_END}/login`);
  await expect(page.getByRole('main').getByText('Sign in to see this.')).toHaveCount(4);
  await expect(page.locator('[data-connection-state=connected]')).toBeVisible();
  await expect(page.getByRole('button')).toHaveCount(0);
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
    await route.fulfill({ json: { name: 'pat@example.com', role: 'VIEWER', csrfToken: 't' } });
  });
  const answered = page.waitForResponse(`${BACK_END}/api/captures/unstored`);
  await page.goto('/');
  await (await answered).finished();
  await settle(page);
  await expect(page.getByText('Loading…')).toHaveCount(4);
  say();
  await expect(page.getByText('An approver can ask CKA to try again.')).toBeVisible();
});

test('somebody without a role is told what to do about it', async ({ page }) => {
  await refuse(page, 403);
  await signedInAs(page, null);
  await page.goto('/');
  await expect(who(page)).toContainText('pat@example.com has not been given access yet. Ask your CKA administrator.');
  await expect(page.getByRole('main').getByText('Your access does not allow this.')).toHaveCount(4);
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
  expect((await changed).headers()['x-csrf-token']).toBe('mock-token');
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
  await expect(page.getByRole('main').getByText('The back end answered with an error (500).')).toHaveCount(4);
  await settle(page);
  expect(asked).toBeLessThanOrEqual(5); // The header's own question, and one for each of the page's.
});

test('signing out says that it is under way', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.route(`${BACK_END}/logout`, () => {});
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('button', { name: 'Signing out…' })).toBeDisabled();
});
