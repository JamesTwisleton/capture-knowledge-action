import { readFileSync } from 'node:fs';
import { expect, type Locator, type Page, test } from '@playwright/test';
import type { Action } from '../lib/api';
import { open, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const ACTIONS = `${BACK_END}/api/actions`;
const TICKETS = `${BACK_END}/api/work-items`;
const NOW = new Date('2026-12-22T10:06:00Z');

const EXAMPLES: Action[] = JSON.parse(readFileSync('../backend/src/test/resources/api/actions.json', 'utf8'));
const example = (id: number) => EXAMPLES.find((action) => action.id === id)!;
const COMMENT = example(1); // on 149
const CLOSE = example(2); // of 142
const [MENTION] = JSON.parse(readFileSync('../backend/src/test/resources/api/unmatched-mentions.json', 'utf8'));

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name });
const waiting = (page: Page) => section(page, 'Waiting for an answer');
const card = (page: Page, name: string) => waiting(page).getByRole('article', { name });
const settle = (page: Page) => page.waitForTimeout(200);

/** Lets the page ask again until `check` holds. More than once, because an answer may be slow to arrive. */
const afterAsking = (page: Page, check: () => Promise<void>) =>
  expect(async () => {
    await page.clock.runFor(3_000);
    await check();
  }).toPass();
const soon = { timeout: 1_000 };

type Sent = { answer: string; ids: number[] };

/** A back end that remembers answers. Change `actions` to have something happen elsewhere. */
async function backEnd(page: Page, actions: Action[]) {
  const state = {
    actions,
    sent: [] as Sent[],
    /** What becomes of an accepted action. */
    accepted: { state: 'APPLIED' } as Partial<Action>,
    /** Awaited after the decision is saved and before it is answered. */
    beforeAnswer: async () => {},
  };
  await page.route(`${ACTIONS}?**`, (route) => {
    const { searchParams } = new URL(route.request().url());
    const wanted = state.actions.filter((action) => action.state === searchParams.get('state'));
    return route.fulfill({ json: wanted.slice(0, Number(searchParams.get('limit') ?? 100)) });
  });
  await page.route(ACTIONS, (route) => route.fulfill({ json: state.actions.slice(0, 100) }));
  await page.route(/\/api\/actions\/(accept|reject)$/, async (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    const answer = route.request().url().split('/').pop()!;
    const { ids } = route.request().postDataJSON() as { ids: number[] };
    state.sent.push({ answer, ids });
    const decided = { decidedBy: 'Sam', decidedAt: NOW.toISOString() };
    const change: Partial<Action> = answer === 'accept' ? state.accepted : { state: 'REJECTED' };
    state.actions = state.actions.map((action) => (ids.includes(action.id) ? { ...action, ...decided, ...change } : action));
    await state.beforeAnswer();
    await route.fulfill({ json: state.actions.filter((action) => ids.includes(action.id)) });
  });
  return state;
}

function gate() {
  let open = () => {};
  const opened = new Promise<void>((resolve) => (open = resolve));
  return { open, opened };
}

test('a card shows the ticket, the passage and why CKA suggests it', async ({ page }) => {
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  await expect(comment.getByRole('link', { name: 'Polling test fails now and then' })).toHaveAttribute(
    'href',
    'https://github.com/example/demo/issues/149',
  );
  await expect(comment.getByRole('blockquote')).toHaveText('Priya: the polling one is still going red now and then.');
  await expect(comment).toContainText('CKA is 78% sure this ticket was discussed. It comments by itself from 90%.');
  await expect(comment).toContainText('From Sprint 14 refinement. Suggested by anthropic, claude-sonnet-5.');
  await expect(comment).toContainText('Found 23 minutes ago.');
  await expect(page.getByRole('link', { name: 'Triage' })).toHaveAttribute('aria-current', 'page');
});

test('a request to close looks different, and says why a person decides', async ({ page }) => {
  await open(page, '/triage');
  const close = card(page, 'Close ticket 142');
  await expect(close).toContainText("Somebody said the trigger phrase with this ticket's number, and CKA is 93% sure");
  await expect(close).toContainText('A person always decides that.');
  await expect(close).toContainText('Closes the ticket');
  await expect(close.getByRole('button', { name: 'Accept: close 142' })).toBeVisible();
  await expect(close).toContainText('Not among the open tickets.');

  const comment = card(page, 'Comment on ticket 149');
  await expect(comment).toContainText('Adds a comment');
  await expect(comment.getByRole('button', { name: 'Accept: comment on 149' })).toBeVisible();
  const border = (of: typeof close) => of.evaluate((element) => getComputedStyle(element).borderLeftColor);
  expect(await border(close)).not.toBe(await border(comment));
});

test('a comment held back by the limit says so', async ({ page }) => {
  await backEnd(page, [{ ...COMMENT, confidence: 0.955 }]);
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  const why =
    'CKA is 95.5% sure this ticket was discussed. It comments by itself from 90%, but this meeting had used up its automatic comments.';
  await expect(comment).toContainText(why);
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(comment.getByRole('status')).toHaveText(/^Comment posted/);
  await expect(comment).toContainText(why);
});

test('accepting sends that proposal once, and the card then says what happened', async ({ page }) => {
  const state = await backEnd(page, [CLOSE, COMMENT]);
  const answer = gate();
  state.beforeAnswer = () => answer.opened;
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(comment.getByRole('status')).toHaveText('Sending your answer…');
  await expect(comment.getByRole('button')).toHaveCount(0);
  await expect(card(page, 'Close ticket 142').getByRole('button', { name: 'Accept' })).toBeEnabled();

  answer.open();
  await expect(comment.getByRole('status')).toHaveText('Comment posted. Accepted by Sam.');
  await expect(comment.getByRole('button')).toHaveCount(0);
  await expect(section(page, 'Done and rejected')).toContainText('Ticket 149');
  expect(state.sent).toEqual([{ answer: 'accept', ids: [1] }]);
});

test('the reply is believed, even if the lists cannot be read again', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149')).toBeVisible();
  await settle(page);
  state.beforeAnswer = async () => {
    await page.route(/\/api\/actions(\?.*)?$/, (route) => route.abort());
  };
  state.accepted = { state: 'ACCEPTED' };
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText('Accepted by Sam. CKA is doing it now.');
});

test('accepting a close sends it by itself', async ({ page }) => {
  const state = await backEnd(page, [CLOSE, COMMENT]);
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: close 142' }).click();
  await expect(card(page, 'Close ticket 142').getByRole('status')).toHaveText('Ticket closed. Accepted by Sam.');
  expect(state.sent).toEqual([{ answer: 'accept', ids: [2] }]);
});

test('rejecting says that nothing was done', async ({ page }) => {
  const state = await backEnd(page, [CLOSE, COMMENT]);
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Reject: close 142' }).click();
  await expect(card(page, 'Close ticket 142').getByRole('status')).toHaveText(
    'Rejected by Sam. Nothing was done to the ticket.',
  );
  expect(state.sent).toEqual([{ answer: 'reject', ids: [2] }]);
});

test('an accepted action that failed says why, on its card and under Failed', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  state.accepted = { state: 'FAILED', error: 'GitHub answered 502' };
  await open(page, '/triage');
  await expect(section(page, 'Failed')).toContainText('None.');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText(
    'Failed: GitHub answered 502. Accepted by Sam.',
  );
  await expect(section(page, 'Failed').getByRole('article')).toContainText('Failed: GitHub answered 502.');
});

test('"accept all" takes the comments on the screen and no close', async ({ page }) => {
  const comments = [11, 12, 13].map((id) => ({ ...COMMENT, id, workItemId: String(id) }));
  const state = await backEnd(page, [CLOSE, ...comments]);
  const answer = gate();
  state.beforeAnswer = () => answer.opened;
  await open(page, '/triage');
  await expect(waiting(page)).toContainText('Closing a ticket is never included.');

  // One that arrives now is not on the screen yet, so it must not be taken in.
  const late = { ...COMMENT, id: 14, workItemId: '14' };
  state.actions = [late, ...state.actions];
  await page.getByRole('button', { name: 'Accept 3 comments' }).click();
  await expect(card(page, 'Comment on ticket 12').getByRole('status')).toHaveText('Sending your answer…');
  await expect(page.getByRole('button', { name: 'Accept 0 comments' })).toBeDisabled();
  answer.open();
  for (const { workItemId } of comments) {
    await expect(card(page, `Comment on ticket ${workItemId}`).getByRole('status')).toHaveText(/^Comment posted/);
  }
  await expect(card(page, 'Close ticket 142').getByRole('button', { name: 'Accept' })).toBeEnabled();
  await expect(card(page, 'Comment on ticket 14').getByRole('button', { name: 'Accept' })).toBeEnabled();
  expect(state.sent).toHaveLength(1);
  expect(state.sent[0].answer).toBe('accept');
  expect(state.sent[0].ids.toSorted()).toEqual([11, 12, 13]);
});

test('accepting several shows each result as it comes, and waits longer than 10 seconds', async ({ page }) => {
  const comments = [11, 12].map((id) => ({ ...COMMENT, id, workItemId: String(id) }));
  const state = await backEnd(page, comments);
  const answer = gate();
  state.beforeAnswer = async () => {
    const all = state.actions;
    state.actions = [all[0], comments[1]]; // The second has not been reached.
    await answer.opened;
    state.actions = all;
  };
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept 2 comments' }).click();
  await afterAsking(page, () => expect(card(page, 'Comment on ticket 11').getByRole('status')).toHaveText('Comment posted. Accepted by Sam.', soon));
  const second = card(page, 'Comment on ticket 12');
  await expect(second.getByRole('status')).toHaveText('Sending your answer…');

  await page.clock.runFor(100_000);
  await settle(page);
  await expect(waiting(page).getByRole('alert')).toBeEmpty();
  await expect(second.getByRole('status')).toHaveText('Sending your answer…');
  answer.open();
  await expect(second.getByRole('status')).toHaveText('Comment posted. Accepted by Sam.');
});

const LONG = 'The export to a spreadsheet leaves out the last column when a folder has more than a thousand files in it, on Windows';

test('cards keep their order when one is answered and when others arrive', async ({ page }) => {
  const state = await backEnd(page, [CLOSE, COMMENT]);
  await open(page, '/triage');
  const names = () => waiting(page).getByRole('article').evaluateAll((cards) => cards.map((c) => c.ariaLabel));
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText(/^Comment posted/);
  state.actions = [{ ...COMMENT, id: 9, workItemId: '160' }, ...state.actions];
  await afterAsking(page, () => expect(card(page, 'Comment on ticket 160')).toBeVisible(soon));
  expect(await names()).toEqual(['Comment on ticket 149', 'Close ticket 142', 'Comment on ticket 160']);
});

test("nothing that happens to a card moves the next card's buttons", async ({ page }) => {
  const heldBack = { ...COMMENT, confidence: 0.95, workItemId: 'PLATFORM-12345' };
  const state = await backEnd(page, [CLOSE, heldBack]);
  const titles = gate();
  await page.route(TICKETS, async (route) => {
    await titles.opened;
    await route.fulfill({ json: [{ id: heldBack.workItemId, title: LONG, url: 'https://github.com/example/demo/issues/149' }] });
  });
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket PLATFORM-12345');
  const button = page.getByRole('button', { name: 'Accept: close 142' });
  await expect(comment).toContainText('Reading its title…');
  // From the top of the page, because a click may scroll it.
  const place = () => button.evaluate((element) => element.getBoundingClientRect().top + window.scrollY);
  const before = await place();

  titles.open();
  await expect(comment.getByRole('link')).toBeVisible();
  expect(await place()).toBe(before);

  const refuse = `${ACTIONS}/accept`;
  await page.route(refuse, (route) =>
    route.request().method() === 'OPTIONS' ? route.continue() : route.fulfill({ status: 503, json: { detail: LONG } }),
  );
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(waiting(page).getByRole('alert')).toContainText(LONG);
  await expect(waiting(page).getByRole('alert')).toBeInViewport({ ratio: 1 });
  expect(await place()).toBe(before);
  await page.unroute(refuse);

  const answer = gate();
  state.beforeAnswer = () => answer.opened;
  state.accepted = { state: 'FAILED', error: LONG };
  await page.clock.runFor(600); // Its buttons came back just now, and a second tap on them is ignored at first.
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(comment.getByRole('status')).toHaveText('Sending your answer…');
  expect(await place()).toBe(before);
  answer.open();
  await expect(comment.getByRole('status')).toContainText('Failed: ');
  expect(await place()).toBe(before);
});

test('a card growing older moves nothing', async ({ page }) => {
  // Titles of every length, because only some leave a line with room for "just now" and not for "1 minute ago".
  const fresh = Array.from({ length: 50 }, (_, i) => ({
    ...COMMENT,
    id: 100 + i,
    meetingTitle: 'a review '.repeat(10).slice(0, 10 + i),
    createdAt: NOW.toISOString(),
  }));
  await backEnd(page, fresh);
  await open(page, '/triage');
  const cards = waiting(page).getByRole('article');
  await expect(cards.last()).toContainText('Found just now.');
  const heights = () => cards.evaluateAll((all) => all.map((card) => card.getBoundingClientRect().height));
  const before = await heights();
  await settle(page);
  await page.clock.runFor(57_000);
  await afterAsking(page, () => expect(cards.last()).toContainText('Found 1 minute ago.', soon));
  expect(await heights()).toEqual(before);
});

test('titles are asked for once, and again only for a ticket not seen before', async ({ page }) => {
  const failed = { ...example(5), id: 20 };
  const state = await backEnd(page, [failed, COMMENT]);
  await page.route(
    `${ACTIONS}?state=FAILED`,
    async (route) => {
      await settle(page); // Long enough for the page to ask too early.
      await route.fallback();
    },
    { times: 1 },
  );
  let asked = 0;
  let answer = gate();
  answer.open();
  await page.route(TICKETS, async (route) => {
    asked++;
    await answer.opened;
    await route.fallback();
  });
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149').getByRole('link')).toBeVisible();
  await expect(section(page, 'Failed').getByRole('link')).toBeVisible();
  for (let i = 0; i < 3; i++) {
    await settle(page);
    await page.clock.runFor(3_000);
  }
  expect(asked).toBe(1);

  answer = gate();
  state.actions = [failed, CLOSE, COMMENT];
  await afterAsking(page, () => expect.poll(() => asked, soon).toBe(2));
  await expect(card(page, 'Close ticket 142')).toContainText('Reading its title…');
  answer.open();
  await expect(card(page, 'Close ticket 142')).toContainText('Not among the open tickets.');

  // 142 is closed, so it stays unknown. That must not stop the next one from being looked for.
  state.actions = [{ ...COMMENT, id: 9, workItemId: '160' }, failed, CLOSE, COMMENT];
  await afterAsking(page, () => expect.poll(() => asked, soon).toBe(3));
});

test('a card can still be answered when titles cannot be read', async ({ page }) => {
  // Not `unroute`: just after one, WebKit under Playwright can lose a request.
  let broken = true;
  let asked = 0;
  await page.route(TICKETS, (route) => {
    asked++;
    return broken ? route.fulfill({ status: 502, json: { detail: 'GitHub answered 502' } }) : route.continue();
  });
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  await expect(comment).toContainText('Its title could not be read. GitHub answered 502');
  await expect(comment.getByRole('button', { name: 'Accept' })).toBeEnabled();

  broken = false;
  await settle(page);
  await page.clock.runFor(59_000);
  await settle(page);
  expect(asked).toBe(1);
  await page.clock.runFor(1_000);
  await expect(comment.getByRole('link')).toBeVisible();
});

test('one that somebody else answered cannot be answered here', async ({ page }) => {
  const state = await backEnd(page, [CLOSE, COMMENT]);
  await open(page, '/triage');
  await expect(card(page, 'Close ticket 142').getByRole('button', { name: 'Accept' })).toBeVisible();
  await settle(page);
  state.actions = [{ ...CLOSE, state: 'REJECTED', decidedBy: 'Kim', decidedAt: NOW.toISOString() }];
  await afterAsking(page, () => expect(card(page, 'Close ticket 142').getByRole('status')).toHaveText(/^Rejected by Kim/, soon));
  await expect(card(page, 'Close ticket 142').getByRole('button')).toHaveCount(0);
  // Not among the newest 100 either, so how it went is not known here.
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText(/^This has been answered\./);
  await expect(page.getByRole('button', { name: 'Accept 0 comments' })).toBeDisabled();
});

test('a refused answer says why, and can be sent again', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  const refused = { status: 503, json: { detail: 'Set CKA_USER_NAME in app/.env' } };
  await page.route(`${ACTIONS}/accept`, (route) =>
    route.request().method() === 'OPTIONS' ? route.continue() : route.fulfill(refused),
  );
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(waiting(page).getByRole('alert')).toHaveText(
    '“Accept: comment on 149, from Sprint 14 refinement” failed. Set CKA_USER_NAME in app/.env If it was carried out after all, its buttons will go.Dismiss',
  );
  await comment.getByRole('button', { name: 'Accept' }).click();
  await settle(page);

  await page.clock.runFor(600); // Its buttons came back just now, and a second tap on them is ignored at first.
  await page.unroute(`${ACTIONS}/accept`);
  const answer = gate();
  state.beforeAnswer = async () => {
    state.actions = [COMMENT];
    await answer.opened;
    state.actions = [{ ...COMMENT, state: 'APPLIED', decidedBy: 'Sam' }];
  };
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(comment.getByRole('status')).toHaveText('Sending your answer…');
  await expect(waiting(page).getByRole('alert')).toHaveCSS('opacity', '0');
  answer.open();
  await expect(comment.getByRole('status')).toHaveText(/^Comment posted/);
  await page.clock.runFor(1_000);
  await expect(waiting(page).getByRole('alert')).toBeEmpty();
});

for (const how of ['dismissed', 'settled elsewhere']) {
  test(`a tap meant for a message presses nothing underneath, even just after it is ${how}`, async ({ page }) => {
    const many = Array.from({ length: 12 }, (_, i) => ({ ...CLOSE, id: 60 - i, workItemId: String(60 - i) }));
    const state = await backEnd(page, many);
    let broken = true;
    await page.route(`${ACTIONS}/accept`, (route) =>
      broken && route.request().method() !== 'OPTIONS'
        ? route.fulfill({ status: 503, json: { detail: 'No.' } })
        : route.fallback(),
    );
    await open(page, '/triage');
    await page.getByRole('button', { name: 'Accept: close 49' }).click();
    await page.getByRole('button', { name: 'Accept: close 50' }).click();
    const message = waiting(page).getByRole('alert');
    await expect(message).toContainText('close 50');
    await expect(message).not.toContainText('close 49');
    broken = false;

    // Scroll until another ticket's button is exactly under "Dismiss".
    const middle = async (button: Locator) => {
      const { x, y, width, height } = (await button.boundingBox())!;
      return { x: x + width / 2, y: y + height / 2 };
    };
    const dismiss = message.getByRole('button', { name: 'Dismiss' });
    const target = await middle(dismiss);
    const under = page.getByRole('button', { name: 'Accept: close 57' });
    await page.evaluate((by) => window.scrollBy(0, by), (await middle(under)).y - target.y);
    const covered = (await under.boundingBox())!;
    const x = Math.max(target.x, covered.x + 5);
    expect(Math.abs((await middle(under)).y - target.y)).toBeLessThan(5);

    if (how === 'dismissed') await page.mouse.click(x, target.y);
    else {
      await settle(page);
      state.actions = state.actions.map((action) => (action.id === 50 ? { ...action, state: 'REJECTED' } : action));
      await page.clock.runFor(3_000);
    }
    await expect(message).toHaveCSS('opacity', '0');
    await page.clock.runFor(900);
    await page.mouse.click(x, target.y);
    await settle(page);
    expect(state.sent).toEqual([]);

    await page.clock.runFor(1_000);
    await expect(message).toBeEmpty();
    await page.mouse.click(x, target.y);
    await expect.poll(() => state.sent.map(({ ids }) => ids)).toEqual([[57]]);
  });
}

test('a reply with nothing in it is no problem', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  await page.route(`${ACTIONS}/accept`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    state.actions = [{ ...COMMENT, state: 'APPLIED', decidedBy: 'Sam' }];
    return route.fulfill({ status: 204 });
  });
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText('Comment posted. Accepted by Sam.');
});

test('an answer that was carried out but whose reply was lost shows as done', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  await page.route(`${ACTIONS}/accept`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    state.actions = [{ ...COMMENT, state: 'APPLIED', decidedBy: 'Sam', decidedAt: NOW.toISOString() }];
    return route.abort();
  });
  await open(page, '/triage');
  const comment = card(page, 'Comment on ticket 149');
  await comment.getByRole('button', { name: 'Accept' }).click();
  await expect(comment.getByRole('status')).toHaveText('Comment posted. Accepted by Sam.');
  await expect(waiting(page).getByRole('alert')).toHaveCSS('opacity', '0');
});

const hundred = (action: Action) => Array.from({ length: 100 }, (_, i) => ({ ...action, id: 200 - i }));

test('an old proposal shows, although 100 newer actions hide it from the plain list', async ({ page }) => {
  await backEnd(page, [...hundred(example(4)), COMMENT]);
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149')).toBeVisible();
});

test('an old proposal shows, although 100 newer ones wait', async ({ page }) => {
  await backEnd(page, [...hundred({ ...COMMENT, workItemId: '160' }), COMMENT]);
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149')).toBeVisible();
});

test('an old proposal that fails after a lost reply says that it failed', async ({ page }) => {
  const state = await backEnd(page, [...hundred(example(4)), COMMENT]);
  await page.route(`${ACTIONS}/accept`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    state.actions = [...hundred(example(4)), { ...COMMENT, state: 'FAILED', error: 'GitHub answered 502', decidedBy: 'Sam' }];
    return route.abort();
  });
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText(/^Failed: GitHub answered 502/);
});

test('says so when nothing is waiting', async ({ page }) => {
  await backEnd(page, []);
  await open(page, '/triage');
  await expect(waiting(page)).toContainText('Nothing is waiting.');
  await expect(section(page, 'Done and rejected')).toContainText('None.');
});

test('failed actions show the reason, and who asked for them', async ({ page }) => {
  await open(page, '/triage');
  const failed = section(page, 'Failed');
  await expect(failed.getByRole('article', { name: 'Comment on ticket 128' })).toContainText(
    'Failed: GitHub answered 502. Accepted by Sam.',
  );
  await expect(failed.getByRole('article', { name: 'Comment on ticket 138' })).toContainText('CKA decided this by itself.');
  await expect(failed.getByRole('article')).toHaveCount(2);
});

test('a failed action that a person asked for claims no more than is known', async ({ page }) => {
  // A linked mention, or one that was held back: the back end does not say which.
  await backEnd(page, [{ ...example(5), confidence: 0.64, threshold: 0.5, meetingTitle: null }]);
  await open(page, '/triage');
  const failed = section(page, 'Failed').getByRole('article');
  await expect(failed).toContainText("CKA's score for it was 64%.");
  await expect(failed).toContainText('From a meeting CKA could not record.');
});

test('one that was dismissed is listed', async ({ page }) => {
  await backEnd(page, [{ ...example(5), state: 'DISMISSED' }]);
  await open(page, '/triage');
  await expect(section(page, 'Done and rejected').getByRole('listitem')).toContainText('Failed, then dismissed.');
});

test('the rest are listed with what became of them', async ({ page }) => {
  await open(page, '/triage');
  const rows = section(page, 'Done and rejected').getByRole('listitem');
  await expect(rows).toHaveText([
    'Ticket 133Comment posted. Accepted by Sam.4 minutes ago',
    'Ticket 151Rejected by Sam. Nothing was done to the ticket.4 minutes ago',
    'Ticket 142Comment posted. CKA decided this by itself.23 minutes ago',
  ]);
});

test('the track record shows its evidence, and offers no switch', async ({ page }) => {
  await open(page, '/triage');
  const record = section(page, 'Closing tickets: how often people agreed');
  await expect(record).toContainText('People accepted 11 of 11 proposed closes in 30 days.');
  await expect(record).toContainText('Automatic closing is not available yet.');
  await expect(record.getByRole('button')).toHaveCount(0);

  const trust = [{ type: 'CLOSE', windowDays: 30, accepted: 7, rejected: 2 }];
  await page.route(`${BACK_END}/api/trust`, (route) => route.fulfill({ json: trust }));
  await page.reload();
  await expect(record).toContainText('Shown after 10 decisions in 30 days. So far: 9.');
  await expect(record).not.toContainText('Automatic closing');
});

test('a passage is shown whole, however long, before anybody can accept it', async ({ page }) => {
  // CKA keeps up to 1,000 letters, or one sentence that is longer.
  const excerpt = `${'Tom: it is slow.\n'.repeat(57)}Priya: do not touch it.`;
  await backEnd(page, [{ ...COMMENT, excerpt }]);
  await page.route(`${BACK_END}/api/unmatched-mentions`, (route) => route.fulfill({ json: [{ ...MENTION, state: 'OPEN', excerpt }] }));
  await open(page, '/triage');
  for (const name of ['Waiting for an answer', 'Unmatched mentions']) {
    const passage = section(page, name).getByRole('blockquote');
    expect(await passage.innerText()).toBe(excerpt);
    // Nothing is cut off by the box round it.
    expect(await passage.evaluate(({ scrollHeight, clientHeight }) => scrollHeight - clientHeight)).toBeLessThanOrEqual(1);
  }
});

test('words from a meeting, a model or a ticket are shown, never run', async ({ page }) => {
  const attack = '<img src=x onerror="document.title=1"><b>bold</b>';
  const action = { ...COMMENT, excerpt: attack, meetingTitle: attack, provider: attack, model: attack };
  const others = ['1', '2'].map((workItemId) => ({ ...COMMENT, id: 50 + Number(workItemId), workItemId }));
  await backEnd(page, [...others, action, { ...example(7), error: attack }]);
  await page.route(TICKETS, (route) =>
    route.fulfill({
      json: [
        { id: '149', title: attack, url: 'javascript:document.title=1' },
        { id: '138', title: attack, url: 'https://github.com/example/demo/issues/138' },
        { id: '1', title: 'Not encrypted', url: 'http://tickets.example/1' },
        { id: '2', title: 'No address', url: null },
      ],
    }),
  );
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149').getByRole('blockquote')).toHaveText(attack);
  await expect(waiting(page)).toContainText('Not encrypted');
  await expect(waiting(page)).toContainText('No address');
  await expect(section(page, 'Failed')).toContainText(`Failed: ${attack}`);
  await expect(section(page, 'Failed').getByRole('link', { name: attack })).toBeVisible();
  await expect(waiting(page).getByText(attack)).not.toHaveCount(0);
  await expect(waiting(page).getByRole('link')).toHaveCount(0);
  await expect(page.locator('main img, main b')).toHaveCount(0);
});

test('when the back end stops, the cards stay where they are and it says so', async ({ page }) => {
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149')).toBeVisible();
  const button = page.getByRole('button', { name: 'Accept: close 142' });
  await expect(card(page, 'Close ticket 142')).toContainText('Not among');
  // At many widths, because the two messages wrap at different ones.
  const places = async () => {
    const tops = [];
    for (let width = 340; width <= 820; width += 20) {
      await page.setViewportSize({ width, height: 800 });
      tops.push(await button.evaluate((element) => element.getBoundingClientRect().top + window.scrollY));
    }
    return tops;
  };
  const before = await places();
  await settle(page);
  await page.route(`${BACK_END}/**`, (route) => route.abort());
  await afterAsking(page, () => expect(waiting(page)).toContainText('Cannot connect to the back end. This is the last answer it gave.', soon));
  await expect(page.locator('[data-connection-state=disconnected]')).toBeVisible();
  expect(await places()).toEqual(before);
});

test('leaving the page stops its questions, even if an answer comes back afterwards', async ({ page }) => {
  const state = await backEnd(page, [COMMENT]);
  const answer = gate();
  state.beforeAnswer = () => answer.opened;
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect.poll(() => state.sent.length).toBe(1);
  await page.getByRole('link', { name: 'Status' }).click();
  await expect(page.getByRole('heading', { name: 'Status', level: 1 })).toBeVisible();
  await settle(page);

  const asked: string[] = [];
  page.on('request', (request) => asked.push(request.url()));
  answer.open();
  await settle(page);
  await page.clock.runFor(10_000);
  await settle(page);
  expect(asked.filter((url) => url.includes('/api/actions') || url.includes('/api/trust'))).toEqual([]);
  expect(asked).toContain(`${BACK_END}/api/status`);
});

test('nothing is wider than the screen, and a finger can hit the buttons', async ({ page, isMobile }) => {
  const long = 'x'.repeat(300);
  await backEnd(page, [{ ...COMMENT, excerpt: long, meetingTitle: long, workItemId: '149' }, { ...example(4), decidedBy: long }]);
  await open(page, '/triage');
  await expect(card(page, 'Comment on ticket 149')).toBeVisible();
  await expect(section(page, 'Done and rejected').getByRole('listitem')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  if (!isMobile) return;
  for (const button of await page.getByRole('button').all()) {
    expect((await button.boundingBox())?.height).toBeGreaterThanOrEqual(44);
  }
});

test("answering keeps the keyboard's place on the page", async ({ page }) => {
  await backEnd(page, [CLOSE, COMMENT]);
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).focus();
  await page.keyboard.press('Enter');
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toBeFocused();
});

test('proposals can be answered one after another from the keyboard', async ({ page, isMobile }) => {
  test.skip(isMobile, 'Tab does not reach links and buttons in Safari unless a setting is changed');
  const state = await backEnd(page, [{ ...COMMENT, id: 3, workItemId: '151' }, COMMENT]);
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).focus();
  await page.keyboard.press('Enter');
  await expect(card(page, 'Comment on ticket 149').getByRole('status')).toHaveText(/^Comment posted/);
  await page.keyboard.press('Tab');
  await expect(page.getByRole('button', { name: 'Accept: comment on 151' })).toBeFocused();
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await expect(card(page, 'Comment on ticket 151').getByRole('status')).toHaveText(/^Rejected/);
  expect(state.sent).toEqual([{ answer: 'accept', ids: [1] }, { answer: 'reject', ids: [3] }]);
});

test('a viewer reads every card, has no button, and is told who has', async ({ page }) => {
  await backEnd(page, [COMMENT, CLOSE]);
  await signedInAs(page, 'VIEWER');
  await open(page, '/triage');
  await expect(waiting(page)).toContainText('You can read these. An approver can accept or reject them.');
  await expect(waiting(page).getByRole('article')).toHaveCount(2);
  await expect(waiting(page).getByRole('button')).toHaveCount(0);
});

test('an approver has every button, and is told why the titles are missing', async ({ page }) => {
  await backEnd(page, [COMMENT, CLOSE]);
  await signedInAs(page, 'APPROVER');
  await page.route(TICKETS, (route) => route.fulfill({ status: 403, body: '' }));
  await open(page, '/triage');
  await expect(card(page, 'Close ticket 142')).toContainText('Your access does not include ticket titles.');
  await expect(waiting(page).getByRole('button')).toHaveCount(5);
});

test('a close is not sent when somebody else has signed in since the card was shown', async ({ page }) => {
  const state = await backEnd(page, [CLOSE]);
  await signedInAs(page, 'APPROVER');
  await open(page, '/triage');
  await expect(card(page, 'Close ticket 142')).toBeVisible();
  await settle(page);
  await signedInAs(page, 'APPROVER', 'kim@example.com');
  await page.getByRole('button', { name: 'Accept: close 142' }).click();
  await expect(page.getByText('The last button pat@example.com pressed did nothing')).toBeVisible();
  await settle(page);
  expect(state.sent).toEqual([]);
});

test('an answer refused because of who gave it was not carried out, and the page does not wonder', async ({ page }) => {
  await backEnd(page, [COMMENT]);
  await page.route(`${ACTIONS}/accept`, (route) =>
    route.request().method() === 'OPTIONS' ? route.fallback() : route.fulfill({ status: 403, body: '' }),
  );
  await open(page, '/triage');
  await page.getByRole('button', { name: 'Accept: comment on 149' }).click();
  await expect(waiting(page).getByRole('alert')).toHaveText(
    '“Accept: comment on 149, from Sprint 14 refinement” failed. Your access does not allow this. Ask your CKA administrator.Dismiss',
  );
});
