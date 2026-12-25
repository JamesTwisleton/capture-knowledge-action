import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Action, Mention, Suggestion, Ticket } from '../lib/api';
import { open, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const NOW = new Date('2026-12-22T10:16:00Z');

const examples = <T>(file: string): T => JSON.parse(readFileSync(`../backend/src/test/resources/api/${file}.json`, 'utf8'));
const [MENTION] = examples<Mention[]>('unmatched-mentions');
const TICKETS = examples<Ticket[]>('work-items');
const [LOWER, MODEL] = examples<Suggestion[]>('suggestions');
const RAISE: Suggestion = { ...LOWER, kind: 'RAISE_FLOOR', from: 0.5, to: 0.655, caution: 'Nobody will see them.' };

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name, exact: true });
const card = (page: Page) => section(page, 'Unmatched mentions').getByRole('article').first();
const suggestion = (page: Page, index = 0) => section(page, 'Suggestions').getByRole('article').nth(index);
const settle = (page: Page) => page.waitForTimeout(200);

/** A back end that remembers. `reply` is what a mention becomes, or `refused` is why nothing does. */
async function backEnd(page: Page, things: { mentions?: Mention[]; suggestions?: Suggestion[] } = {}) {
  const state = {
    mentions: [MENTION],
    suggestions: [LOWER, MODEL],
    ...things,
    sent: [] as string[],
    ticketsRead: 0,
    refused: '',
    reply: {} as Partial<Mention>,
  };
  await page.route(`${BACK_END}/api/unmatched-mentions`, (route) =>
    route.fulfill({ json: state.mentions }), // Those answered too, as the real one does.
  );
  await page.route(`${BACK_END}/api/suggestions`, (route) => route.fulfill({ json: state.suggestions }));
  await page.route(`${BACK_END}/api/work-items`, (route) => {
    state.ticketsRead++;
    return state.refused ? route.fulfill({ status: 502, json: { detail: state.refused } }) : route.fulfill({ json: TICKETS });
  });
  await page.route(/\/api\/(unmatched-mentions\/\d+\/\w+|thresholds)$/, (route) => {
    const request = route.request();
    if (request.method() === 'OPTIONS') return route.fallback();
    state.sent.push(`${request.method()} ${new URL(request.url()).pathname} ${request.postData()}`);
    if (state.refused) return route.fulfill({ status: 409, json: { detail: state.refused } });
    if (request.url().endsWith('thresholds')) return route.fulfill({ json: {} });
    const id = Number(request.url().split('/').at(-2));
    state.mentions = state.mentions.map((mention) => (mention.id === id ? { ...mention, ...state.reply } : mention));
    return route.fulfill({ json: state.mentions.find((mention) => mention.id === id) });
  });
  return state;
}

/** Opens the page, asks for the tickets and waits for the list of them. */
async function chooseFrom(page: Page) {
  await open(page, '/triage');
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(card(page).getByRole('combobox')).toBeVisible();
  await page.clock.runFor(600); // "Dismiss" is where another button was.
  return card(page).getByRole('combobox', { name: 'Which ticket was meant?' });
}

test('a mention shows the passage, how sure CKA is and where it is from', async ({ page }) => {
  await open(page, '/triage');
  await expect(card(page)).toContainText('Tom: and the token thing, whatever its number is.');
  await expect(card(page)).toContainText('CKA is 64% sure that this is about a ticket.');
  await expect(card(page)).toContainText('From Sprint 14 refinement. Found 33 minutes ago.');
  await expect(card(page)).toContainText('Dismiss: no ticket was meant. Nothing is posted. This cannot be undone.');
});

test('a mention is linked to the ticket somebody chooses, and says where the comment is', async ({ page }) => {
  const state = await backEnd(page);
  state.reply = { state: 'LINKED', workItemId: TICKETS[1].id, decidedBy: 'sam@example.com' };
  const choice = await chooseFrom(page);
  await expect(choice.getByRole('option')).toHaveCount(TICKETS.length + 1);
  const link = card(page).getByRole('button', { name: 'Link: from Sprint 14 refinement' });
  await expect(link).toBeDisabled();
  await expect(card(page)).toContainText(
    'Link: CKA comments on the ticket at once, with a link to the meeting’s note, unless it has commented there about this meeting. No AI model is asked. This cannot be undone.',
  );

  await choice.selectOption(TICKETS[1].id);
  const actionsRead = page.waitForRequest(/state=FAILED/); // The comment is an action, in another list.
  await link.click();
  await expect(card(page).getByRole('status')).toHaveText(
    `Linked to ticket ${TICKETS[1].id} by sam@example.com. The comment is under “Done and rejected”, or under “Failed” with the reason.`,
  );
  await actionsRead;
  await expect(card(page).getByRole('button')).toHaveCount(0);
  await expect(card(page).getByRole('combobox')).toHaveCount(0);
  expect(state.sent).toEqual([`POST /api/unmatched-mentions/1/link {"workItemId":"${TICKETS[1].id}"}`]);
});

test('the tickets are read only when somebody wants to choose one, and once for every card', async ({ page }) => {
  const state = await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2 }] });
  await open(page, '/triage');
  await expect(section(page, 'Unmatched mentions').getByRole('article')).toHaveCount(2);
  await settle(page);
  const before = state.ticketsRead; // The proposals ask once for their titles.
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(section(page, 'Unmatched mentions').getByRole('combobox')).toHaveCount(2);
  await page.clock.runFor(9_000);
  await settle(page);
  expect(state.ticketsRead).toBe(before + 1);
});

test('says why the tickets could not be read, once, and asks again when told to', async ({ page }) => {
  const state = await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2 }] });
  state.refused = 'GitHub answered 502';
  await open(page, '/triage');
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(section(page, 'Unmatched mentions').getByRole('alert')).toHaveCount(1);
  await expect(card(page).getByRole('alert')).toContainText('The open tickets could not be read. GitHub answered 502');
  state.refused = '';
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(card(page).getByRole('combobox')).toBeVisible();
  await expect(card(page).getByRole('alert')).toHaveCount(0);
});

test('asking for the tickets keeps the keyboard’s place, and takes it from nobody', async ({ page }) => {
  const state = await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2 }] });
  await open(page, '/triage');
  const cards = section(page, 'Unmatched mentions').getByRole('article');
  const ask = (index: number) => cards.nth(index).getByRole('button', { name: 'Link to a ticket…: from Sprint 14 refinement' });
  state.refused = 'GitHub answered 502';
  await ask(0).press('Enter');
  await expect(cards.first().getByRole('alert')).toBeVisible();
  await expect(ask(0)).toBeFocused();

  state.refused = '';
  await ask(1).press('Enter');
  await expect(cards.first().getByRole('combobox')).toBeVisible();
  await expect(cards.nth(1).getByRole('combobox')).toBeFocused();

  // A refusal is read out from where the answer is said, and the list of tickets comes back without taking over.
  await cards.nth(1).getByRole('combobox').selectOption(TICKETS[0].id);
  state.refused = 'No';
  await page.clock.runFor(600);
  await cards.nth(1).getByRole('button', { name: 'Link: ' }).press('Enter');
  await expect(cards.nth(1).getByRole('alert')).toBeVisible();
  await expect(cards.nth(1).getByRole('status')).toBeFocused();
});

test('tickets that arrive late do not take the keyboard from another card', async ({ page }) => {
  await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2 }] });
  await open(page, '/triage');
  let answerNow = () => {};
  const held = new Promise<void>((resolve) => (answerNow = resolve));
  await page.route(`${BACK_END}/api/work-items`, async (route) => {
    await held;
    await route.fallback();
  });
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).press('Enter');
  const other = section(page, 'Unmatched mentions').getByRole('article').nth(1).getByRole('button', { name: 'Dismiss' });
  await other.focus();
  answerNow();
  await expect(card(page).getByRole('combobox')).toBeVisible();
  await expect(other).toBeFocused();
});

test('somebody who asks on a second card while the tickets are read chooses there, and the page does not jump', async ({ page }) => {
  const state = await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2 }] });
  await open(page, '/triage');
  await settle(page);
  const before = state.ticketsRead;
  let answerNow = () => {};
  const held = new Promise<void>((resolve) => (answerNow = resolve));
  await page.route(`${BACK_END}/api/work-items`, async (route) => {
    await held;
    await route.fallback();
  });
  const cards = section(page, 'Unmatched mentions').getByRole('article');
  await cards.first().getByRole('button', { name: 'Link to a ticket…' }).press('Enter');
  await cards.nth(1).getByRole('button', { name: 'Reading the open tickets…' }).press('Enter');
  await page.evaluate(() => scrollTo(0, 0));
  answerNow();
  await expect(cards.nth(1).getByRole('combobox')).toBeFocused();
  expect(await page.evaluate(() => scrollY)).toBe(0);
  expect(state.ticketsRead).toBe(before + 1);
});

test('says so when there is no ticket to link to, and can look again', async ({ page }) => {
  await backEnd(page);
  let tickets: Ticket[] = [];
  await page.route(`${BACK_END}/api/work-items`, (route) => route.fulfill({ json: tickets }));
  await open(page, '/triage');
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(card(page).getByRole('alert')).toHaveText('CKA found no open tickets.');
  await expect(card(page).getByRole('button', { name: 'Link: ' })).toHaveCount(0);
  tickets = TICKETS;
  await card(page).getByRole('button', { name: 'Link to a ticket…' }).click();
  await expect(card(page).getByRole('combobox')).toBeVisible();
});

test('a dismissed mention says who by, and stays where it was', async ({ page }) => {
  const state = await backEnd(page, { mentions: [MENTION, { ...MENTION, id: 2, excerpt: 'Another' }] });
  state.reply = { state: 'DISMISSED', decidedBy: 'sam@example.com' };
  await open(page, '/triage');
  await card(page).getByRole('button', { name: 'Dismiss: from Sprint 14 refinement' }).click();
  await expect(card(page).getByRole('status')).toHaveText('Dismissed by sam@example.com.');
  expect(state.sent).toEqual(['POST /api/unmatched-mentions/1/dismiss {}']);
});

test('a mention somebody else resolved says so', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await expect(card(page).getByRole('button', { name: 'Dismiss' })).toBeVisible();
  await settle(page);
  state.mentions = [{ ...MENTION, state: 'DISMISSED', decidedBy: 'pat@example.com' }];
  await page.clock.runFor(3_000);
  await expect(card(page).getByRole('status')).toHaveText('Dismissed by pat@example.com.');
  await expect(card(page).getByRole('button')).toHaveCount(0);

  await settle(page);
  state.mentions = []; // Only the newest are listed.
  await page.clock.runFor(3_000);
  await expect(card(page).getByRole('status')).toHaveText('This is no longer in the list. It may have been answered.');

  state.mentions = [{ ...MENTION, state: 'LINKED', workItemId: '1', decidedBy: 'pat@example.com' }];
  await open(page, '/triage'); // Somebody who opens the page now has nothing to answer.
  await expect(section(page, 'Unmatched mentions')).toContainText('None.');
});

test('a refused link says why, and keeps what was chosen', async ({ page }) => {
  const state = await backEnd(page);
  const choice = await chooseFrom(page);
  await choice.selectOption(TICKETS[0].id);
  state.refused = 'This meeting has no note to link to';
  await card(page).getByRole('button', { name: 'Link: ' }).click();
  await expect(card(page).getByRole('alert')).toContainText('“Link” failed. This meeting has no note to link to.');
  await expect(choice).toHaveValue(TICKETS[0].id);
});

test('lowering the line says what follows, how weak the evidence is, and sends exactly what was suggested', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  const lower = suggestion(page);
  await expect(lower).toContainText('Comment without asking from 70%, and not from 90%?');
  await expect(lower).toContainText('That is 36 of 36 decisions in 30 days.');
  await expect(lower).toContainText(LOWER.caution);
  await expect(lower).toContainText('from the next meeting, CKA posts a comment by itself when it is at least 70% sure, up to its limit for each meeting.');
  await expect(lower).toContainText('No page moves it back yet.');
  await lower.getByRole('button', { name: 'Change threshold to 70%' }).click();
  await expect(lower.getByRole('status')).toHaveText('CKA comments by itself from 70% now.');
  await expect(lower.getByRole('button')).toHaveCount(0);
  expect(state.sent).toEqual(['PUT /api/thresholds {"mention":0.7,"from":0.9}']);
});

test('raising the floor names the other line', async ({ page }) => {
  const state = await backEnd(page, { suggestions: [RAISE] });
  await open(page, '/triage');
  await expect(suggestion(page)).toContainText('Ignore everything below 65.5%, and not below 50%?');
  await expect(suggestion(page)).toContainText('People rejected the comments that CKA was less than 65.5% sure of.');
  await expect(suggestion(page)).toContainText('Nobody will see them.');
  await suggestion(page).getByRole('button', { name: 'Change floor to 65.5%' }).click();
  await expect(suggestion(page).getByRole('status')).toHaveText('CKA ignores everything below 65.5% now.');
  expect(state.sent).toEqual(['PUT /api/thresholds {"mentionFloor":0.655,"from":0.5}']);
});

test('another model is a suggestion with no button', async ({ page }) => {
  await open(page, '/triage');
  await expect(suggestion(page, 1)).toContainText('Try another decision provider or model?');
  await expect(suggestion(page, 1)).toContainText(MODEL.caution);
  await expect(suggestion(page, 1)).toContainText('This is done in CKA’s settings, and not here.');
  await expect(suggestion(page, 1).getByRole('button')).toHaveCount(0);
});

test('a line that somebody moved meanwhile is not moved, and its suggestion says that it is over', async ({ page }) => {
  const state = await backEnd(page);
  state.refused = 'The line is at 0.8 now';
  await open(page, '/triage');
  await suggestion(page).getByRole('button').click();
  await expect(suggestion(page).getByRole('alert')).toContainText('The line is at 0.8 now.');
  await settle(page);
  state.suggestions = [];
  await page.clock.runFor(3_000);
  await expect(suggestion(page).getByRole('status')).toHaveText(
    'CKA no longer suggests this. The line may have been moved, by you or by somebody else.',
  );
  await expect(suggestion(page).getByRole('button')).toHaveCount(0);
  await expect(suggestion(page, 1)).toContainText('CKA no longer suggests this.');
});

test('says so when there is nothing to link and nothing to suggest', async ({ page }) => {
  await backEnd(page, { mentions: [], suggestions: [] });
  await open(page, '/triage');
  await expect(section(page, 'Unmatched mentions')).toContainText('None.');
  await expect(section(page, 'Suggestions')).toContainText('None. CKA suggests something once enough of your decisions agree.');
});

test('somebody who may not see suggestions, or answer mentions, is offered neither', async ({ page }) => {
  for (const role of ['VIEWER', 'APPROVER'] as const) {
    await signedInAs(page, role);
    await open(page, '/triage');
    await expect(card(page)).toContainText('Your access lets you read this, and not answer it.');
    await expect(card(page).getByRole('button')).toHaveCount(0);
    await expect(section(page, 'Suggestions')).toHaveCount(0);
  }
  // Linking needs the list of tickets too. If the back end allows only one of the two, there is nothing to choose from.
  for (const only of ['POST /api/unmatched-mentions/{id}/link', 'GET /api/work-items']) {
    await signedInAs(page, 'APPROVER', undefined, [only]);
    await open(page, '/triage');
    await expect(card(page)).toBeVisible();
    await expect(card(page).getByRole('button')).toHaveCount(0);
  }
});

test('hidden characters cannot show one ticket as another', async ({ page }) => {
  await backEnd(page, { mentions: [{ ...MENTION, meetingTitle: '\u202eStand-up' }], suggestions: [] });
  await page.route(`${BACK_END}/api/work-items`, (route) =>
    route.fulfill({ json: [{ id: '142', title: '\u202egub nigoL', url: null }] }),
  );
  await expect((await chooseFrom(page)).getByRole('option').last()).toHaveText('142: gub nigoL');
  await expect(page.getByRole('main')).not.toContainText('\u202e');
});

test('nothing in a passage, title or caution runs, or is wider than the screen', async ({ page, isMobile }) => {
  const attack = '<img src=x onerror="window.ran = 1">' + 'x'.repeat(300);
  await backEnd(page, {
    mentions: [{ ...MENTION, excerpt: attack, meetingTitle: attack }],
    suggestions: [{ ...LOWER, caution: attack }],
  });
  await page.route(`${BACK_END}/api/work-items`, (route) => route.fulfill({ json: [{ id: '1', title: attack, url: null }] }));
  const choice = await chooseFrom(page);
  await expect(suggestion(page)).toContainText(attack);
  await expect(card(page)).toContainText(attack);
  await expect(page.locator('main img')).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  if (!isMobile) return;
  expect((await choice.boundingBox())!.height).toBeGreaterThanOrEqual(44);
  // Below 16px an iPhone zooms in on it.
  expect(await choice.evaluate((select) => parseFloat(getComputedStyle(select).fontSize))).toBeGreaterThanOrEqual(16);
});
