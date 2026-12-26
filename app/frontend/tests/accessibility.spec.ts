import { readdirSync, readFileSync } from 'node:fs';
import AxeBuilder from '@axe-core/playwright';
import { expect, type Page, test } from '@playwright/test';
import { signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const example = (file: string) => JSON.parse(readFileSync(`../backend/src/test/resources/api/${file}.json`, 'utf8'));
const pending = example('actions').filter(({ state }: { state: string }) => state === 'PENDING');

/** What stands in for each [part] of an address. */
const PARTS: Record<string, string> = { chainId: '01a29d20-56c0-7000-8000-000000000001' };

/** Every page there is, from the folders, so that a new one is checked without anybody remembering to add it. */
const PAGES = readdirSync('app', { recursive: true, encoding: 'utf8' })
  .filter((file) => /(^|\/)page\.tsx$/.test(file))
  .map((file) => `/${file.replace(/\/?page\.tsx$/, '')}`.replace(/\[(\w+)\]/g, (_, part) => PARTS[part] ?? `no-example-for-${part}`));

const answerAll = (page: Page, answer: Parameters<Page['route']>[1]) =>
  page.route(`${BACK_END}/**`, (route, request) => (request.url().endsWith('/api/me') ? route.fallback() : answer(route, request)));

/** Each way a page can be. What it must show is there so that a state that was never reached is not a pass. */
const STATES: Record<string, { set: (page: Page) => Promise<unknown>; shows: string; onStatus?: string; then?: (page: Page) => Promise<unknown> }> = {
  'with everything': { set: async () => {}, shows: 'Connected' },
  'with everything on it opened': {
    set: async () => {},
    shows: 'Connected',
    then: async (page) => {
      // Opened by the keyboard, which nothing that moves can put off.
      for (const summary of await page.locator('summary').all()) await summary.press('Enter');
      for (const name of [/^Link to a ticket/, /^Edit/, /^Add a prompt/]) {
        const button = page.getByRole('button', { name }).first();
        if (await button.count()) await button.press('Enter');
      }
      await expect(page.getByRole('button', { name: /^Reading/ })).toHaveCount(0);
    },
  },
  'in demo mode': {
    set: (page) => page.route(`${BACK_END}/api/status`, (route) => route.fulfill({ json: { ...example('status'), demo: true } })),
    shows: 'Connected',
    onStatus: 'This is the demo.',
  },
  'with nothing in it': {
    set: (page) =>
      answerAll(page, (route, request) => (/(status|health|note|me)$/.test(request.url()) ? route.fallback() : route.fulfill({ json: [] }))),
    shows: 'Connected',
    onStatus: 'None captured yet.',
  },
  loading: { set: (page) => answerAll(page, () => {}), shows: 'Loading…' },
  'when requests fail': {
    set: (page) => answerAll(page, (route) => route.fulfill({ status: 500, json: { detail: 'The disk is full' } })),
    shows: 'The disk is full.',
  },
  'when CKA has stopped': { set: (page) => page.route(`${BACK_END}/**`, (route) => route.abort()), shows: 'Cannot connect to the back end.' },
  'for a viewer': { set: (page) => signedInAs(page, 'VIEWER'), shows: '(viewer)' },
  'when refused': {
    set: async (page) => {
      await signedInAs(page, 'VIEWER');
      await answerAll(page, (route) => route.fulfill({ status: 403 }));
    },
    shows: 'Your access does not allow this.',
  },
  'signed out': { set: (page) => page.route(`${BACK_END}/api/**`, (route) => route.fulfill({ status: 401 })), shows: 'Sign in to see this.' },
};

/** What axe finds against WCAG 2.2 AA, in one line each. */
async function problems(page: Page) {
  const { violations } = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .options({ rules: { 'label-content-name-mismatch': { enabled: true } } }) // Off unless asked for, and what Voice Control needs.
    .analyze();
  return violations.flatMap(({ id, nodes }) => nodes.map(({ target, failureSummary }) => `${id}: ${target} ${failureSummary}`));
}

/** What a finger could miss: anything to press that is under 44 by 44 points. */
const small = (page: Page) =>
  page.evaluate(() =>
    [...document.querySelectorAll<HTMLElement>('a, button, input, select, textarea, summary')]
      .filter((control) => control.checkVisibility())
      .map((control) => ({ control, box: control.getBoundingClientRect() }))
      .filter(({ box }) => box.width < 44 || box.height < 43.9)
      .map(({ control, box }) => `${control.outerHTML.slice(0, 90)} is ${Math.round(box.width)} by ${Math.round(box.height)}`),
  );

/** What weak eyes could miss: a box to fill in, or the tab you are on, whose edge is under three times as light as what is round it. */
const faint = (page: Page) =>
  page.evaluate(() => {
    const numbers = (colour: string) => colour.match(/[\d.]+/g)!.map(Number);
    const light = ([r, g, b]: number[]) => {
      const [x, y, z] = [r, g, b].map((c) => (c / 255 <= 0.04045 ? c / 255 / 12.92 : ((c / 255 + 0.055) / 1.055) ** 2.4));
      return 0.2126 * x + 0.7152 * y + 0.0722 * z + 0.05;
    };
    return [...document.querySelectorAll('input, select, textarea, [aria-current]')]
      .filter((box) => {
        const { borderTopColor, backgroundColor } = getComputedStyle(box);
        const [r, g, b, alpha = 1] = numbers(borderTopColor);
        const inside = numbers(backgroundColor);
        const edge = [r, g, b].map((colour, i) => colour * alpha + inside[i] * (1 - alpha));
        return light(edge) / light(inside) < 3;
      })
      .map((box) => box.outerHTML.slice(0, 90));
  });

for (const address of PAGES) {
  for (const [state, { set, shows, onStatus, then }] of Object.entries(STATES)) {
    test(`${address} works for everybody ${state}`, async ({ page }, { project }) => {
      await set(page);
      await page.goto(address);
      await expect(page.getByText(shows).first()).toBeVisible();
      if (onStatus && address === '/') await expect(page.getByText(onStatus)).toBeVisible();
      if (state !== 'loading') await expect(page.getByText('Loading…')).toHaveCount(0);
      await then?.(page);
      expect.soft(await problems(page)).toEqual([]);
      expect.soft(await faint(page)).toEqual([]);
      if (project.name !== 'desktop') expect.soft([...new Set(await small(page))]).toEqual([]);
      // As narrow as a laptop's window zoomed to four times its size.
      await page.setViewportSize({ width: 320, height: 256 });
      expect.soft(await page.evaluate(() => document.documentElement.scrollWidth), 'nothing is wider than the screen').toBe(320);
    });
  }
}

/** What a keyboard is on, as a person would know it. */
const focused = (page: Page) =>
  page.evaluate(() => {
    const on = document.activeElement!;
    return on === document.body ? 'nothing' : (on.getAttribute('aria-label') ?? on.textContent);
  });

test('the keyboard reaches everything there is to press, and the shell never hides it', async ({ page, browserName }) => {
  test.skip(browserName === 'webkit', 'Safari leaves links out unless a setting says otherwise');
  for (const address of PAGES) {
    for (const size of [{ width: 1280, height: 720 }, { width: 400, height: 600 }, { width: 320, height: 256 }]) {
      await page.setViewportSize(size);
      await page.goto(address);
      await expect(page.getByText('Loading…')).toHaveCount(0);
      const there = await page.evaluate(() => {
        const controls = [...document.querySelectorAll<HTMLElement>('a, button, input, select, textarea, summary')];
        return controls.filter((control) => control.checkVisibility() && !control.matches(':disabled')).length;
      });
      const hidden: string[] = [];
      const walk = async (key: string) => {
        for (let i = 0; i < there; i++) {
          await page.keyboard.press(key);
          const found = await page.evaluate(() => {
            const on = document.activeElement!;
            const { left, top, width, height } = on.getBoundingClientRect();
            const middle = document.elementFromPoint(left + Math.min(width, 40) / 2, top + height / 2);
            return { name: on.textContent, seen: !!middle && on.contains(middle), on: on !== document.body };
          });
          expect(found.on, `${key} ${i + 1} of ${there} on ${address}`).toBe(true);
          if (!found.seen) hidden.push(`${found.name} at ${size.width}`);
        }
      };
      await walk('Tab');
      await page.keyboard.press('Tab'); // Out of the end.
      await walk('Shift+Tab');
      expect.soft(hidden, address).toEqual([]);
    }
  }
});

test('each page has its own name, which a screen reader says when somebody goes there', async ({ page }) => {
  await page.goto('/');
  await expect(page).toHaveTitle('Status · CKA');
  const said = page.locator('next-route-announcer [role=alert]');
  for (const name of ['Triage', 'Prompts']) {
    await page.getByRole('link', { name }).click();
    await expect(page).toHaveTitle(`${name} · CKA`);
    await expect(said).toHaveText(`${name} · CKA`);
  }
  await page.goto(`/meetings/${PARTS.chainId}`);
  await expect(page).toHaveTitle(`${example('note').title} · CKA`);
  await expect(page.getByRole('status').filter({ hasText: example('note').title })).toHaveCount(1);
});

test('a part of a page that cannot be read says so aloud', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByText('Loading…')).toHaveCount(0);
  const failed = page.getByRole('region', { name: 'Meetings', exact: true }).getByRole('status');
  await expect(failed).toBeEmpty(); // There before it is needed, or a screen reader may say nothing.
  await page.route(`${BACK_END}/api/meetings?*`, (route) => route.fulfill({ status: 500, json: { detail: 'The disk is full' } }));
  await expect(failed).toHaveText('The disk is full. This is the last answer it gave.');
});

test('so does the list of what is waiting, though its buttons must not move', async ({ page }) => {
  await page.goto('/triage');
  const said = page.getByRole('region', { name: 'Waiting for an answer' }).getByRole('status');
  await expect(said.filter({ hasText: 'Closing a ticket is never included.' })).toHaveCount(1);
  await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ status: 500, json: { detail: 'The disk is full' } }));
  await expect(said.filter({ hasText: 'The disk is full. This is the last answer it gave.' })).toHaveCount(1);

  await page.unrouteAll();
  await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ json: [] }));
  await page.reload();
  await expect(said.filter({ hasText: 'Nothing is waiting.' })).toHaveCount(1);
  await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ status: 500, json: { detail: 'The disk is full' } }));
  await expect(said.filter({ hasText: 'The disk is full. This is the last answer it gave.' })).toHaveCount(1);
});

test('one part that hangs while the rest answers says so aloud', async ({ page }) => {
  await page.clock.install();
  await page.goto('/');
  await expect(page.getByText('Loading…')).toHaveCount(0);
  let asked = 0;
  await page.route(`${BACK_END}/api/meetings?*`, () => void asked++);
  await page.clock.runFor(3_000);
  await expect.poll(() => asked).toBe(1);
  await page.clock.runFor(10_000);
  await expect(page.getByRole('region', { name: 'Meetings', exact: true }).getByRole('status')).toHaveText('The back end did not answer in time. This is the last answer it gave.');
});

test('a lost connection is said once, and not for each part of the page', async ({ page }) => {
  await page.clock.install();
  for (const address of ['/', '/triage']) {
    await page.goto(address);
    await expect(page.getByText('Loading…')).toHaveCount(0);
    await page.route(`${BACK_END}/**`, (route) => route.abort());
    await page.clock.runFor(3_000);
    await expect.poll(() => page.getByText('Cannot connect to the back end.').count()).toBeGreaterThan(5);
    await expect(page.getByRole('status').filter({ hasText: 'Cannot connect' })).toHaveCount(1);
    await page.unrouteAll();
  }
});

test('what arrives while the page is open is announced, once', async ({ page }) => {
  await page.clock.install();
  let list = pending;
  await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ json: list }));
  await page.goto('/triage');
  const said = page.getByRole('region', { name: 'Waiting for an answer' }).getByText('since you opened this page');
  await expect(page.getByText('Loading…')).toHaveCount(0);
  await expect(said).toHaveCount(0);
  const [first] = list;
  list = [{ ...first, id: 901 }, ...list];
  await page.clock.runFor(3000);
  await expect(said).toHaveText('1 more under “Waiting for an answer” since you opened this page.');
  // One goes as another comes.
  list = [{ ...first, id: 902 }, ...list.slice(0, -1)];
  await page.clock.runFor(3000);
  await expect(said).toHaveText('2 more under “Waiting for an answer” since you opened this page.');
});

test('the keyboard keeps its place when a button that was pressed goes', async ({ page }) => {
  const comment = { ...pending[0], id: 903, type: 'COMMENT' }; // In no other list, which would say what it was.
  await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ json: [comment] }));
  await page.route(`${BACK_END}/api/actions/accept`, (route) => route.fulfill({ status: 500, json: { detail: 'The disk is full' } }));
  await page.goto('/triage');
  await page.getByRole('button', { name: 'Accept 1 comment' }).press('Enter');
  expect(await focused(page)).toContain('Closing a ticket is never included');
  await page.getByRole('button', { name: 'Dismiss', exact: true }).last().press('Enter');
  await expect(page.getByRole('button', { name: 'Dismiss', exact: true })).toHaveCount(0);
  // Where the answer to that proposal will be said, beside its buttons.
  await expect(page.getByRole('article', { name: /^Comment on/ }).first().getByRole('status')).toBeFocused();
});

test('asking for a stuck meeting again keeps the keyboard’s place, whether it works or not', async ({ page }) => {
  let status = 500;
  await page.route(`${BACK_END}/api/captures/unstored/retry`, (route) => route.fulfill({ status, json: { detail: 'The disk is full' } }));
  await page.goto('/');
  const again = page.getByRole('region', { name: 'Stuck meetings' }).getByRole('button', { name: /^Try again/ }).first();
  await again.press('Enter');
  await expect(page.getByText('The disk is full')).toBeVisible();
  await expect(again).toBeFocused();
  status = 202;
  await again.press('Enter');
  await expect(page.getByText(/^Asked for /)).toBeFocused();
});

test('and after a tap, which Safari does not count as going to the button', async ({ page }) => {
  await page.route(`${BACK_END}/api/captures/unstored/retry`, (route) => route.fulfill({ status: 202 }));
  await page.goto('/');
  await page.waitForTimeout(700); // Longer than a press is ignored after the page has moved.
  await page.getByRole('button', { name: /^Try again/ }).first().click();
  await expect(page.getByText(/^Asked for /)).toBeFocused();
});

test('a prompt that could not be saved leaves the keyboard on Save', async ({ page }) => {
  await page.route(`${BACK_END}/api/prompts`, (route, request) =>
    request.method() === 'POST' ? route.fulfill({ status: 500, json: { detail: 'The disk is full' } }) : route.fallback(),
  );
  await page.goto('/prompts');
  await page.getByRole('button', { name: /^Edit/ }).first().press('Enter');
  await page.getByRole('textbox').fill('Be brief.');
  const save = page.getByRole('button', { name: 'Save' });
  await save.press('Enter');
  await expect(page.getByText(/The disk is full/)).toBeVisible();
  await expect(save).toBeFocused();
});
