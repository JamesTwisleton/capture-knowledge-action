import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Action, FailedStep } from '../lib/api';
import { signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const NOW = new Date('2026-12-22T10:16:00Z');

const examples = <T>(file: string): T => JSON.parse(readFileSync(`../backend/src/test/resources/api/${file}.json`, 'utf8'));
const [JUDGING, NOTE] = examples<FailedStep[]>('failed-steps');
const ACTIONS = examples<Action[]>('actions');
const action = (id: number) => ACTIONS.find((action) => action.id === id)!;
const COMMENT = action(7); // on 138, by CKA itself
const CLOSE: Action = { ...action(2), id: 8, state: 'FAILED', error: 'GitHub answered 502.', decidedBy: 'Sam' }; // of 142

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name, exact: true });
const failed = (page: Page, name: string) => section(page, 'Failed').getByRole('article', { name });
const unfinished = (page: Page, name: string) =>
  section(page, 'Meetings CKA could not finish').getByRole('article', { name });
const settle = (page: Page) => page.waitForTimeout(200);

type Things = { actions: Action[]; steps: FailedStep[] };

/** A back end that remembers. `reply` says what becomes of what somebody asked for, or refuses it. */
async function backEnd(page: Page, things: Partial<Things>) {
  const state = {
    actions: [] as Action[],
    steps: [] as FailedStep[],
    ...things,
    sent: [] as string[],
    reply: {} as Partial<Action> | Partial<FailedStep> | { refused: string } | 'nothing',
    beforeAnswer: async () => {},
  };
  await page.route(/\/api\/actions(\?.*)?$/, (route) => {
    const wanted = new URL(route.request().url()).searchParams.get('state');
    return route.fulfill({ json: state.actions.filter((action) => !wanted || action.state === wanted) });
  });
  const open = ({ state }: FailedStep) => state === 'FAILED' || state === 'RETRYING';
  await page.route(`${BACK_END}/api/failed-steps`, (route) => route.fulfill({ json: state.steps.filter(open) }));
  await page.route(/\/api\/(actions|failed-steps)\/\d+\/\w+$/, async (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    const [list, id, answer] = route.request().url().split('/').slice(-3);
    state.sent.push(`${route.request().method()} ${list} ${id} ${answer} ${route.request().postData()}`);
    await state.beforeAnswer();
    const { reply } = state;
    if (reply === 'nothing') return route.abort();
    if ('refused' in reply) return route.fulfill({ status: 409, json: { detail: reply.refused } });
    const change = <T extends { id: number }>(things: T[]) =>
      things.map((thing) => (thing.id === Number(id) ? { ...thing, ...reply } : thing));
    if (list === 'actions') state.actions = change(state.actions);
    else state.steps = change(state.steps);
    await route.fulfill({ json: [...state.actions, ...state.steps].find((thing) => thing.id === Number(id)) });
  });
  return state;
}

test('a failed comment can be tried again, and its card says what became of it', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT, { ...COMMENT, id: 9, workItemId: '128' }] });
  state.reply = { state: 'APPLIED', error: null };
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await expect(card).toContainText('Failed: GitHub answered 502. CKA tried it by itself.');
  await expect(card).toContainText('Try again: posts the comment, unless it did arrive the first time. No AI model is asked.');
  await expect(card).toContainText('Dismiss: CKA gives this up, and leaves the ticket as it is. This cannot be undone.');
  await card.getByRole('button', { name: 'Try again: comment on 138' }).click();

  await expect(card.getByRole('status')).toHaveText('Comment posted. CKA did it by itself.');
  await expect(card.getByRole('button')).toHaveCount(0);
  await expect(card).not.toContainText('GitHub answered 502');
  await expect(failed(page, 'Comment on ticket 128').getByRole('button')).toHaveCount(2);
  expect(state.sent).toEqual(['POST actions 7 retry {}']);
});

test('a failed close says what trying again does to the ticket', async ({ page }) => {
  await backEnd(page, { actions: [CLOSE] });
  await page.goto('/triage');
  await expect(failed(page, 'Close ticket 142')).toContainText(
    'Try again: closes the ticket, unless somebody has ever reopened it. No AI model is asked.',
  );
});

test('one that fails again says the new reason, and can be tried again', async ({ page }) => {
  const state = await backEnd(page, { actions: [CLOSE] });
  state.reply = { error: 'Somebody reopened it.' };
  await page.goto('/triage');
  const card = failed(page, 'Close ticket 142');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card).toContainText('Failed: Somebody reopened it');
  await expect(card.getByRole('button', { name: 'Try again' })).toBeEnabled();
  await expect(card.getByRole('status')).toBeEmpty();
});

test('a dismissed failure stays where it was, and says so', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.reply = { state: 'DISMISSED' };
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Dismiss: comment on 138' }).click();
  await expect(card.getByRole('status')).toHaveText('Failed, then dismissed.');
  await expect(card.getByRole('button')).toHaveCount(0);
  expect(state.sent).toEqual(['POST actions 7 dismiss {}']);

  await settle(page);
  state.actions = [{ ...COMMENT, id: 9, workItemId: '128' }, ...state.actions];
  await page.clock.runFor(3_000);
  await expect(section(page, 'Failed').getByRole('heading', { level: 3 })).toHaveText([
    'Comment on ticket 138',
    'Comment on ticket 128',
  ]);
});

test('one press asks once, and the buttons go while it is on its way', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  let answerNow = () => {};
  const held = new Promise<void>((resolve) => (answerNow = resolve));
  state.beforeAnswer = () => held;
  state.reply = { state: 'APPLIED' };
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('status')).toHaveText('Sending your answer…');
  await expect(card.getByRole('button')).toHaveCount(0);
  answerNow();
  await expect(card.getByRole('status')).toContainText('Comment posted.');
  expect(state.sent).toHaveLength(1);
});

test('a refusal says why, and one with no answer says that it may have been done', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.reply = { refused: 'Nothing can be decided now' };
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('alert')).toContainText('“Try again” failed. Nothing can be decided now.');

  state.reply = { error: 'It answered 503.' }; // Tried, and failed again, so the refusal is history.
  await page.clock.runFor(1_000);
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card).toContainText('It answered 503.');
  await expect(card.getByRole('alert')).toHaveCount(0);

  state.reply = 'nothing';
  await page.clock.runFor(1_000);
  await card.getByRole('button', { name: 'Dismiss' }).click();
  await expect(card.getByRole('alert')).toHaveText(
    '“Dismiss” failed. Cannot connect to the back end. If it was carried out after all, this will say so soon.',
  );
  state.actions = [{ ...COMMENT, state: 'DISMISSED' }];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('Failed, then dismissed.');
  await expect(card.getByRole('alert')).toHaveCount(0);
});

test('one that somebody else tried again says what became of it', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await expect(card.getByRole('button')).toHaveCount(2);
  await settle(page);
  state.actions = [{ ...COMMENT, state: 'APPLIED' }];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('Comment posted. CKA did it by itself.');
  await expect(card.getByRole('button')).toHaveCount(0);
});

test('a meeting CKA could not finish says what failed, and what each choice costs and sends', async ({ page }) => {
  await page.goto('/');
  const judging = unfinished(page, 'Stand-up');
  await expect(judging).toContainText('CKA could not work out which tickets it was about. Jev answered 503. 9 minutes ago');
  await expect(judging).toContainText('sends the transcript to the same provider again, and may pay for every question again');
  await expect(judging).toContainText(
    'Switch provider: sends this meeting’s transcript to the AI model that writes the summaries, which may be another company, and may pay for it.',
  );
  await expect(judging).toContainText('Its note stays. This cannot be undone.');

  const note = unfinished(page, 'Sprint 15 planning');
  await expect(note).toContainText('Its note could not be saved. Could not write a note to the vault at /vault.');
  await expect(note).toContainText('saves the note from the summary CKA already has. Then CKA looks for');
  await expect(note).toContainText('it goes back to “Stuck meetings”');
});

test('a summary that failed says that another one may be paid for, and a record of CKA’s own that nothing is', async ({ page }) => {
  await backEnd(page, {
    steps: [
      { ...NOTE, id: 5, meetingTitle: 'Retro', step: 'summarise' },
      { ...NOTE, id: 6, meetingTitle: 'Demo', step: 'audit' },
    ],
  });
  await page.goto('/');
  await expect(unfinished(page, 'Retro')).toContainText('Its summary could not be written.');
  await expect(unfinished(page, 'Retro')).toContainText('Try again: sends the transcript to the AI model again, and may pay for another summary.');
  await expect(unfinished(page, 'Demo')).toContainText('Try again: costs nothing, and sends nothing to anybody.');
});

test('switching is offered only where the back end offers it, and otherwise says why not', async ({ page }) => {
  await page.goto('/');
  await expect(unfinished(page, 'Stand-up').getByRole('button', { name: 'Switch provider: Stand-up' })).toBeVisible();
  await expect(unfinished(page, 'Stand-up')).not.toContainText('Why you cannot');
  const note = unfinished(page, 'Sprint 15 planning');
  await expect(note.getByRole('button', { name: 'Switch provider' })).toHaveCount(0);
  await expect(note).toContainText('Why you cannot switch provider: CKA has no other provider for this step.');
});

for (const [button, answer] of [
  ['Try again', 'retry'],
  ['Switch provider', 'switch'],
]) {
  test(`${button} says that it is under way, and then that it has worked`, async ({ page }) => {
    const state = await backEnd(page, { steps: [JUDGING] });
    state.reply = { state: 'RETRYING' };
    await page.goto('/');
    const card = unfinished(page, 'Stand-up');
    await card.getByRole('button', { name: button }).click();
    await expect(card.getByRole('status')).toHaveText('CKA is trying again. Looking for tickets can take 25 minutes.');
    await expect(card.getByRole('button')).toHaveCount(0);
    expect(state.sent).toEqual([`POST failed-steps 2 ${answer} {}`]);

    await settle(page);
    state.steps = [{ ...JUDGING, error: 'It answered 429' }];
    await page.clock.runFor(3_000);
    await expect(card).toContainText('It answered 429.');
    await expect(card.getByRole('button', { name: 'Try again' })).toBeVisible();

    await settle(page);
    state.steps = [];
    await page.clock.runFor(3_000);
    await expect(card.getByRole('status')).toHaveText('This has gone from the list: it has worked, or somebody dismissed it.');
  });
}

test('dismissing a meeting says so, and what CKA cannot read can only be dismissed', async ({ page }) => {
  const state = await backEnd(page, { steps: [{ ...NOTE, meetingTitle: null, error: 'Unreadable' }] });
  state.reply = { state: 'DISMISSED' };
  await page.goto('/');
  const card = unfinished(page, 'Something CKA cannot read');
  await expect(card.getByRole('button')).toHaveCount(1);
  await card.getByRole('button', { name: 'Dismiss' }).click();
  await expect(card.getByRole('status')).toHaveText('Dismissed.');
  expect(state.sent).toEqual(['POST failed-steps 1 dismiss {}']);
});

test('says so when nothing has failed', async ({ page }) => {
  await backEnd(page, {});
  await page.goto('/');
  await expect(section(page, 'Meetings CKA could not finish')).toContainText('None.');
  await page.goto('/triage');
  await expect(section(page, 'Failed')).toContainText('None.');
});

test('each person has the buttons that the back end would let them use, and no others', async ({ page }) => {
  const buttons = async (path: string, name: string) => {
    await page.goto(path);
    const region = section(page, name);
    await expect(region.getByRole('article').first()).toBeVisible();
    return region.getByRole('article').first().getByRole('button').allTextContents();
  };
  await signedInAs(page, 'VIEWER');
  expect(await buttons('/triage', 'Failed')).toEqual([]);
  await expect(section(page, 'Failed').getByRole('article').first()).toContainText('Your access lets you read this, and not answer it.');
  expect(await buttons('/', 'Meetings CKA could not finish')).toEqual([]);

  await signedInAs(page, 'APPROVER');
  expect(await buttons('/triage', 'Failed')).toEqual(['Try again']);
  expect(await buttons('/', 'Meetings CKA could not finish')).toEqual(['Try again']);
  await expect(section(page, 'Meetings CKA could not finish')).not.toContainText('Why you cannot switch');

  // If the back end lets approvers dismiss one day, this page needs no change.
  await signedInAs(page, 'APPROVER', undefined, ['POST /api/actions/{id}/dismiss']);
  expect(await buttons('/triage', 'Failed')).toEqual(['Try again', 'Dismiss']);
});

test('a press where another button was a moment ago does nothing', async ({ page }) => {
  const second = { ...action(1), id: 20, workItemId: '160' };
  const state = await backEnd(page, { actions: [action(1), COMMENT] });
  await page.goto('/triage');
  const retry = failed(page, 'Comment on ticket 138').getByRole('button', { name: 'Try again' });
  const accept = page.getByRole('button', { name: 'Accept: comment on 160' });
  const sent: string[] = [];
  page.on('request', (request) => request.method() === 'POST' && sent.push(request.url()));
  await retry.scrollIntoViewIfNeeded();
  await settle(page);

  // A new proposal pushes the failures down. Its own button goes where Try again was, however the page is laid out.
  const was = (await retry.boundingBox())!;
  state.actions = [action(1), second, COMMENT];
  // Chrome scrolls to hide the move, and Safari does not, so Chrome is stopped from it here.
  await page.addStyleTag({ content: `* { overflow-anchor: none } [aria-label^="Accept: comment on 160"] { position: absolute; top: ${was.y + (await page.evaluate(() => scrollY))}px; left: ${was.x}px }` });
  await page.clock.runFor(3_000);
  await expect(accept).toBeAttached();
  const { x, y } = (await accept.boundingBox())!;
  await page.mouse.click(x + 5, y + 5);
  await settle(page);
  expect(sent).toEqual([]);

  await page.clock.runFor(600);
  await page.mouse.click(x + 5, y + 5);
  await expect.poll(() => sent).toEqual([`${BACK_END}/api/actions/accept`]);
});

test('words from a failure are shown as text', async ({ page }) => {
  const attack = '<img src=x onerror="window.ran = 1">';
  await backEnd(page, { steps: [{ ...JUDGING, meetingTitle: attack, error: attack, whyNotSwitch: attack, switchTo: null }], actions: [{ ...COMMENT, error: attack }] });
  await page.goto('/');
  await expect(unfinished(page, attack)).toContainText(attack);
  await page.goto('/triage');
  await expect(section(page, 'Failed')).toContainText(attack);
  await expect(page.locator('main img')).toHaveCount(0);
});

test('nothing is wider than the screen, and a finger can hit the buttons', async ({ page, isMobile }) => {
  const long = 'x'.repeat(300);
  await backEnd(page, { steps: [{ ...JUDGING, meetingTitle: long, error: long }], actions: [{ ...COMMENT, error: long }] });
  for (const path of ['/', '/triage']) {
    await page.goto(path);
    const button = page.getByRole('article').getByRole('button', { name: 'Dismiss' });
    await expect(button).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    if (isMobile) expect((await button.boundingBox())?.height).toBeGreaterThanOrEqual(44);
  }
});

test('answering keeps the keyboard’s place', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.reply = { state: 'APPLIED' };
  await page.goto('/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).press('Enter');
  await expect(card.getByRole('status')).toContainText('Comment posted.');
  await expect(card.getByRole('status')).toBeFocused();
});
