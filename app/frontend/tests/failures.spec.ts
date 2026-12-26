import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Action, FailedStep } from '../lib/api';
import { open, signedInAs } from './people';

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
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await expect(card).toContainText('Failed: GitHub answered 502. CKA decided this by itself.');
  await expect(card).toContainText('Try again: posts the comment, unless it did arrive the first time. No AI model is asked.');
  await expect(card).toContainText('Dismiss: CKA gives this up, and leaves the ticket as it is. This cannot be undone.');
  await card.getByRole('button', { name: 'Try again: comment on 138, from Sprint 14 refinement' }).click();

  await expect(card.getByRole('status')).toHaveText('Comment posted. CKA decided this by itself.');
  await expect(card.getByRole('button')).toHaveCount(0);
  await expect(card).not.toContainText('GitHub answered 502');
  await expect(failed(page, 'Comment on ticket 128').getByRole('button')).toHaveCount(2);
  expect(state.sent).toEqual(['POST actions 7 retry {}']);
});

test('a failed close says what trying again does to the ticket', async ({ page }) => {
  await backEnd(page, { actions: [CLOSE] });
  await open(page, '/triage');
  await expect(failed(page, 'Close ticket 142')).toContainText(
    'Try again: closes the ticket if it is open, unless somebody has ever reopened it. It may also post the comment saying why. No AI model is asked.',
  );
});

test('one that fails again says the new reason, and can be tried again', async ({ page }) => {
  const state = await backEnd(page, { actions: [CLOSE] });
  state.reply = { error: 'Somebody reopened it.' };
  await open(page, '/triage');
  const card = failed(page, 'Close ticket 142');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card).toContainText('Failed: Somebody reopened it');
  await expect(card.getByRole('status')).toHaveText('Tried again, and it failed again.');
  await page.clock.runFor(1_000);
  state.reply = { state: 'APPLIED' };
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('status')).toHaveText('Ticket closed. Accepted by Sam.');
  await expect(card.getByRole('button')).toHaveCount(0);
});

test('a retry stays under way while the list cannot be read', async ({ page }) => {
  const state = await backEnd(page, { steps: [JUDGING] });
  state.reply = { state: 'RETRYING' };
  await open(page, '/');
  const card = unfinished(page, 'Stand-up');
  await expect(card.getByRole('button')).toHaveCount(3);
  await page.route(`${BACK_END}/api/failed-steps`, (route) => route.abort());
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(section(page, 'Meetings CKA could not finish')).toContainText('Cannot connect');
  await expect(card.getByRole('status')).toHaveText('CKA is trying again. Looking for tickets can take 25 minutes.');
  await expect(card.getByRole('button')).toHaveCount(0);

  await page.unroute(`${BACK_END}/api/failed-steps`);
  state.steps = [{ ...JUDGING, error: 'It answered 429' }]; // It failed again before anybody saw it under way.
  await backEnd(page, state);
  await page.clock.runFor(3_000);
  await expect(card).toContainText('It answered 429.');
  await expect(card.getByRole('button')).toHaveCount(3);
  await expect(card.getByRole('status')).toHaveText('Tried again, and it failed again.');
});

test('a retry that CKA is still doing gets its buttons back if it fails', async ({ page }) => {
  const state = await backEnd(page, { actions: [CLOSE] });
  state.reply = { state: 'ACCEPTED' };
  await open(page, '/triage');
  const card = failed(page, 'Close ticket 142');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('status')).toHaveText('Accepted by Sam. CKA is doing it now.');
  await settle(page);
  state.actions = [CLOSE];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('Tried again, and it failed again.');
  await expect(card.getByRole('button')).toHaveCount(2);
});

test('a slow answer is waited for', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.beforeAnswer = () => new Promise(() => {});
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect.poll(() => state.sent).toHaveLength(1);
  await page.clock.runFor(50_000);
  await settle(page);
  await expect(card.getByRole('status')).toHaveText('Sending your answer…');
});

test('an answer refused because of who gave it was not carried out, and the page does not wonder', async ({ page }) => {
  await backEnd(page, { actions: [COMMENT] });
  await page.route(/\/retry$/, (route) =>
    route.request().method() === 'OPTIONS' ? route.fallback() : route.fulfill({ status: 403, json: {} }),
  );
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('alert')).toHaveText('“Try again” failed. Your access does not allow this. Ask your CKA administrator.');
});

test('a lost reply is not brought up again once the list has said what happened', async ({ page }) => {
  const state = await backEnd(page, { steps: [JUDGING] });
  state.reply = 'nothing';
  await open(page, '/');
  const card = unfinished(page, 'Stand-up');
  await card.getByRole('button', { name: 'Try again' }).click();
  await expect(card.getByRole('alert')).toContainText('“Try again” failed.');
  await settle(page);
  state.steps = [{ ...JUDGING, state: 'RETRYING' }];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toContainText('CKA is trying again.');
  await settle(page);
  state.steps = [JUDGING];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('button')).toHaveCount(3);
  await expect(card.getByRole('alert')).toHaveCount(0);
});

test('a dismissed failure stays where it was, and says so', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.reply = { state: 'DISMISSED' };
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Dismiss: comment on 138, from Sprint 14 refinement' }).click();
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
  await open(page, '/triage');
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
  await open(page, '/triage');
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
  await expect(card.getByRole('status')).toBeEmpty(); // What the press before it said is history too.
  state.actions = [{ ...COMMENT, state: 'DISMISSED' }];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('Failed, then dismissed.');
  await expect(card.getByRole('alert')).toHaveCount(0);
});

test('one that somebody else tried again says what became of it', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await expect(card.getByRole('button')).toHaveCount(2);
  await settle(page);
  state.actions = [{ ...COMMENT, state: 'APPLIED' }];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('Comment posted. CKA decided this by itself.');
  await expect(card.getByRole('button')).toHaveCount(0);
});

test('a meeting CKA could not finish says what failed, and what each choice costs and sends', async ({ page }) => {
  await open(page, '/');
  const judging = unfinished(page, 'Stand-up');
  await expect(judging).toContainText('CKA could not work out which tickets it was about. Jev answered 503. 9 minutes ago');
  await expect(judging).toContainText('sends the transcript to the provider CKA is set to use, and may pay for every question again');
  await expect(judging).toContainText(
    'Switch provider: sends this meeting’s transcript to the AI model that writes the summaries, which may be another company, and may pay for it.',
  );
  await expect(judging).toContainText('Its note stays. This cannot be undone.');

  const note = unfinished(page, 'Sprint 15 planning');
  await expect(note).toContainText('Its note could not be saved. Could not write a note to the vault at /vault.');
  await expect(note).toContainText('saves the note from the summary CKA already has. Then CKA looks for the meeting’s tickets: that sends the transcript to the decision provider');
  await expect(note).toContainText('it goes back to “Stuck meetings”');
});

test('a summary that failed says that another one may be paid for, and a record of CKA’s own that nothing is', async ({ page }) => {
  await backEnd(page, {
    steps: [
      { ...NOTE, id: 5, meetingTitle: 'Retro', step: 'summarise' },
      { ...NOTE, id: 6, meetingTitle: 'Demo', step: 'audit' },
    ],
  });
  await open(page, '/');
  await expect(unfinished(page, 'Retro')).toContainText('Its summary could not be written.');
  await expect(unfinished(page, 'Retro')).toContainText('Try again: sends the transcript to the AI model again, and may pay for another summary.');
  await expect(unfinished(page, 'Demo')).toContainText('Try again: costs nothing, and sends nothing to anybody.');
  await expect(unfinished(page, 'Demo')).toContainText('Its history stays incomplete, and a proposal may be missing from Triage.');
});

test('switching is offered only where the back end offers it, and otherwise says why not', async ({ page }) => {
  await open(page, '/');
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
    await open(page, '/');
    const card = unfinished(page, 'Stand-up');
    await expect(card.getByRole('button', { name: button })).toHaveAccessibleDescription(/may pay for/);
    let listNow = () => {};
    const held = new Promise<void>((resolve) => (listNow = resolve));
    await page.route(`${BACK_END}/api/failed-steps`, async (route) => {
      await held;
      await route.fallback();
    });
    await card.getByRole('button', { name: button }).click();
    await expect.poll(() => state.sent).toHaveLength(1);
    await settle(page);
    await expect(card.getByRole('button')).toHaveCount(0); // Its answer is here, and the list that shows it is not.
    listNow();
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
  const state = await backEnd(page, { steps: [{ ...NOTE, chainId: null, meetingTitle: null, error: 'Unreadable' }] });
  state.reply = { state: 'DISMISSED' };
  await open(page, '/');
  const card = unfinished(page, 'Something CKA cannot read');
  await expect(card.getByRole('button')).toHaveCount(1);
  await card.getByRole('button', { name: 'Dismiss' }).click();
  await expect(card.getByRole('status')).toHaveText('Dismissed.');
  expect(state.sent).toEqual(['POST failed-steps 1 dismiss {}']);
});

test('a meeting CKA never recorded can still be tried again', async ({ page }) => {
  await backEnd(page, { steps: [{ ...NOTE, meetingTitle: null, step: 'audit' }] });
  await open(page, '/');
  await expect(unfinished(page, 'A meeting CKA could not record').getByRole('button')).toHaveText(['Try again', 'Dismiss']);
});

test('a failure that is in no list any more sends you to the ticket', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await expect(card.getByRole('button')).toHaveCount(2);
  await settle(page);
  state.actions = [];
  await page.clock.runFor(3_000);
  await expect(card.getByRole('status')).toHaveText('This has been answered. If its result does not show here, check the ticket.');
});

test('a hundred failures and more are all asked for', async ({ page }) => {
  const asked = page.waitForRequest((request) => request.url().includes('state=FAILED'));
  await open(page, '/triage');
  expect((await asked).url()).toContain('limit=1000');
});

test('says so when nothing has failed', async ({ page }) => {
  await backEnd(page, {});
  await open(page, '/');
  await expect(section(page, 'Meetings CKA could not finish')).toContainText('None.');
  await open(page, '/triage');
  await expect(section(page, 'Failed')).toContainText('None.');
});

test('each person has the buttons that the back end would let them use, and no others', async ({ page }) => {
  const buttons = async (path: string, name: string) => {
    await open(page, path);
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

for (const next of ['a later press', 'the keyboard']) {
  test(`a press where another button was a moment ago does nothing, and ${next} works`, async ({ page }) => {
    const second = { ...action(1), id: 20, workItemId: '160' };
    const state = await backEnd(page, { actions: [action(1), COMMENT] });
    await open(page, '/triage');
    const retry = failed(page, 'Comment on ticket 138').getByRole('button', { name: 'Try again' });
    const accept = page.getByRole('button', { name: 'Accept: comment on 160' });
    const sent: string[] = [];
    page.on('request', (request) => request.method() === 'POST' && sent.push(request.url()));
    await retry.scrollIntoViewIfNeeded();
    await settle(page);

    // A new proposal pushes the failures down. Its own button goes where Try again was, however the page is laid out.
    const was = (await retry.boundingBox())!;
    state.actions = [action(1), second, COMMENT];
    // A browser may scroll to hide the move, but older ones do not.
    await page.addStyleTag({ content: `* { overflow-anchor: none } [aria-label^="Accept: comment on 160"] { position: absolute; top: ${was.y + (await page.evaluate(() => scrollY))}px; left: ${was.x}px }` });
    // Up to the next answer and no further: the 600 ms that `open` waits are part of the 3 seconds.
    await page.clock.runFor(2_400);
    await expect(accept).toBeAttached();
    const { x, y } = (await accept.boundingBox())!;
    // Another change straight after does not make the first one old.
    await page.evaluate(() => document.querySelector('h1')!.before(document.createElement('hr')));
    await settle(page);
    await page.mouse.click(x + 5, y + 5);
    await settle(page);
    expect(sent).toEqual([]);

    if (next === 'the keyboard') await accept.press('Enter');
    else {
      await page.clock.runFor(600);
      await page.mouse.click(x + 5, y + 5);
    }
    await expect.poll(() => sent).toEqual([`${BACK_END}/api/actions/accept`]);
  });
}

test('words that grow a line move buttons too', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT, { ...COMMENT, id: 9, workItemId: '128' }] });
  await open(page, '/triage');
  await page.addStyleTag({
    content: '* { overflow-anchor: none } .proposal { height: 700px; margin: 0 0 20px } .lede { white-space: pre; line-height: 720px }',
  });
  const second = failed(page, 'Comment on ticket 128').getByRole('button', { name: 'Try again' });
  await second.evaluate((button) => button.scrollIntoView({ block: 'center' }));
  await page.clock.runFor(60_000); // The ages change, so where the buttons are is noticed again.
  await settle(page);
  await page.clock.runFor(600);
  const { x, y } = (await second.boundingBox())!;
  await page.evaluate(() => (document.querySelector('.lede')!.firstChild!.nodeValue = 'One line\nand another'));
  await settle(page);
  expect((await failed(page, 'Comment on ticket 138').getByRole('button', { name: 'Try again' }).boundingBox())!.y).toBeCloseTo(y, 0);
  await page.mouse.click(x + 5, y + 5);
  await settle(page);
  expect(state.sent).toEqual([]);
});

test('the button you aimed at still works when the browser scrolls to keep it under your finger', async ({ page }) => {
  const second = { ...COMMENT, id: 9, workItemId: '128' };
  const state = await backEnd(page, { actions: [action(1), COMMENT, second] });
  state.reply = { state: 'APPLIED' };
  await open(page, '/triage');
  // Cards of one height, so that the first failure moves to exactly where the second was on the page.
  await page.addStyleTag({ content: '.proposal { height: 700px; margin: 0 0 20px } section { margin-top: 0 }' });
  const retry = failed(page, 'Comment on ticket 138').getByRole('button', { name: 'Try again' });
  await page.clock.runFor(60_000); // The ages change, so where the buttons are is noticed again.
  await settle(page);
  await page.clock.runFor(600);
  await retry.evaluate((button) => button.scrollIntoView({ block: 'center' }));
  await settle(page);
  const { x, y } = (await retry.boundingBox())!;
  state.actions = [action(1), { ...action(1), id: 20, workItemId: '160' }, COMMENT, second];
  await page.clock.runFor(3_000);
  await expect(page.getByRole('button', { name: 'Accept: comment on 160' })).toBeAttached();
  await settle(page);
  await page.evaluate((moved) => scrollBy(0, moved), (await retry.boundingBox())!.y - y); // For one that did not.
  expect((await retry.boundingBox())!.y).toBeCloseTo(y, 0);
  await page.mouse.click(x + 5, y + 5);
  await expect.poll(() => state.sent).toEqual(['POST actions 7 retry {}']);
});

test('words from a failure are shown as text', async ({ page }) => {
  const attack = '<img src=x onerror="window.ran = 1">';
  await backEnd(page, { steps: [{ ...JUDGING, meetingTitle: attack, error: attack, whyNotSwitch: attack, switchTo: null }], actions: [{ ...COMMENT, error: attack }] });
  await open(page, '/');
  await expect(unfinished(page, attack)).toContainText(attack);
  await open(page, '/triage');
  await expect(section(page, 'Failed')).toContainText(attack);
  await expect(page.locator('main img')).toHaveCount(0);
});

test('nothing is wider than the screen, and a finger can hit the buttons', async ({ page, isMobile }) => {
  const long = 'x'.repeat(300);
  await backEnd(page, { steps: [{ ...JUDGING, meetingTitle: long, error: long }], actions: [{ ...COMMENT, error: long }] });
  for (const path of ['/', '/triage']) {
    await open(page, path);
    const button = page.getByRole('article').getByRole('button', { name: /^Dismiss: (?!from)/ });
    await expect(button).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    if (isMobile) expect((await button.boundingBox())?.height).toBeGreaterThanOrEqual(44);
  }
});

test('answering keeps the keyboard’s place', async ({ page }) => {
  const state = await backEnd(page, { actions: [COMMENT] });
  state.reply = { state: 'APPLIED' };
  await open(page, '/triage');
  const card = failed(page, 'Comment on ticket 138');
  await card.getByRole('button', { name: 'Try again' }).press('Enter');
  await expect(card.getByRole('status')).toContainText('Comment posted.');
  await expect(card.getByRole('status')).toBeFocused();
});
