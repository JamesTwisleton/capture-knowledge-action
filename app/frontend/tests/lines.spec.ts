import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { MovePreview, Thresholds } from '../lib/api';
import { open, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const PREVIEW: MovePreview = JSON.parse(readFileSync('../backend/src/test/resources/api/thresholds-preview.json', 'utf8'));
const COUNTS = { comments: { accepted: 36, rejected: 2, waiting: 1, automatic: 4 }, mentions: { linked: 5, dismissed: 6, open: 3 } };
const NONE: typeof COUNTS = { comments: { accepted: 0, rejected: 0, waiting: 0, automatic: 0 }, mentions: { linked: 0, dismissed: 0, open: 0 } };

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date('2026-12-22T10:15:59Z') });
  await page.clock.pauseAt(new Date('2026-12-22T10:16:00Z'));
});

const section = (page: Page) => page.getByRole('region', { name: 'How sure CKA must be' });
const line = (page: Page, name = 'To comment without asking') => section(page).getByRole('article', { name });
const FLOOR = 'To show you anything at all';
const choice = (page: Page, name?: string) => line(page, name).getByRole('combobox', { name: 'Change it to' });
const button = (page: Page, name?: string) => line(page, name).getByRole('button');
const later = async (page: Page) => {
  await page.clock.runFor(3_000);
  await page.waitForTimeout(150);
  await page.clock.runFor(600);
};

/** A back end that remembers. `held` keeps the previews back until it is resolved. */
async function backEnd(page: Page, lines: Partial<Thresholds> = {}) {
  const state = { lines: { mention: 0.9, mentionFloor: 0.5, close: 0.9, ...lines }, sent: [] as unknown[], asked: [] as string[], refused: '', counts: COUNTS, held: Promise.resolve() };
  await page.route(/\/api\/thresholds(\/preview.*)?$/, async (route) => {
    const request = route.request();
    if (request.method() === 'OPTIONS') return route.fallback();
    const [, name, to] = /preview\?(\w+)=(.*)/.exec(request.url()) ?? [];
    if (name) {
      state.asked.push(`${name}=${to}`);
      const from = state.lines[name as keyof Thresholds];
      const { refused } = state;
      await state.held;
      if (refused) return route.fulfill({ status: 409, json: { detail: refused } });
      return route.fulfill({ json: { ...PREVIEW, ...state.counts, from, to: Number(to) } });
    }
    if (request.method() === 'PUT') {
      state.sent.push(request.postDataJSON());
      if (state.refused) return route.fulfill({ status: 409, json: { detail: state.refused } });
      const { from, ...moved } = request.postDataJSON();
      if (state.lines[Object.keys(moved)[0] as keyof Thresholds] !== from) return route.fulfill({ status: 409, json: { detail: 'It is elsewhere now.' } });
      state.lines = { ...state.lines, ...moved };
    }
    return route.fulfill({ json: state.lines });
  });
  return state;
}

test('each line shows where it is, and says that a close always waits', async ({ page }) => {
  await open(page, '/triage');
  await expect(line(page)).toContainText('To comment without asking: 90%');
  await expect(line(page, FLOOR)).toContainText('To show you anything at all: 50%');
  await expect(section(page)).toContainText('A close always waits for a person, however sure CKA is.');
  await expect(section(page).getByRole('combobox')).toHaveCount(2); // And so none for closes.
});

test('a line can go only to its own side of the other, and never comments by itself below 50%', async ({ page }) => {
  const state = await backEnd(page, { mention: 0.7, mentionFloor: 0.6 });
  await open(page, '/triage');
  const offered = async (name?: string) => (await choice(page, name).getByRole('option').allTextContents()).slice(1);
  expect(await offered()).toEqual(['65%', '75%', '80%', '85%', '90%', '95%', '100%']);
  expect(await offered(FLOOR)).toEqual(['5%', '10%', '15%', '20%', '25%', '30%', '35%', '40%', '45%', '50%', '55%', '65%']);
  state.lines = { mention: 0.8, mentionFloor: 0.3, close: 0.9 };
  await later(page);
  expect((await offered())[0]).toBe('50%');
});

test('nobody can move a line before they have seen what it would have changed', async ({ page }) => {
  const state = await backEnd(page);
  let answer = () => {};
  state.held = new Promise((resolve) => (answer = resolve));
  await open(page, '/triage');
  await expect(button(page)).toBeDisabled();
  expect(state.asked).toEqual([]);
  await choice(page).selectOption('70%');
  await expect(line(page)).toContainText('Looking at the last weeks…');
  await expect(button(page)).toBeDisabled();
  answer();
  await expect(line(page)).toContainText(
    'Comments that scored from 70% up to 90% in the last 30 days: 36 accepted, 2 rejected, 1 waiting, 4 posted without asking. CKA would have posted them all without asking, the rejected ones too, up to its limit for each meeting.',
  );
  await expect(button(page)).toBeEnabled();
  expect(state.asked).toEqual(['mention=0.7']);
  expect(state.sent).toEqual([]);

  // Another choice has another answer, and until that comes nothing can be pressed.
  state.held = new Promise(() => {});
  await choice(page).selectOption('75%');
  await expect(line(page)).not.toContainText('in the last 30 days');
  await expect(button(page)).toBeDisabled();
});

test('a line is moved from where it was seen, and can be moved back', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page).selectOption('70%');
  await expect(line(page)).toContainText('counts from the next meeting. What waits still waits, and nothing is sent now. Your name is recorded with it.');
  await page.clock.runFor(600);
  await button(page).and(page.getByText('Change to 70%')).click();
  await expect(line(page).getByRole('status')).toHaveText('It was set to 70%.');
  await expect(line(page)).toContainText('To comment without asking: 70%');
  await expect(choice(page)).toHaveValue('');
  await expect(button(page)).toBeDisabled();

  await page.clock.runFor(600);
  await choice(page).selectOption('90%');
  await expect(line(page)).toContainText(
    'Comments that CKA posted without asking in the last 30 days, and that would have waited for a person: 4.',
  );
  await page.clock.runFor(600);
  await button(page).click();
  await expect(line(page).getByRole('status')).toHaveText('It was set to 90%.');
  expect(state.sent).toEqual([
    { mention: 0.7, from: 0.9 },
    { mention: 0.9, from: 0.7 },
  ]);
});

test('raising the floor says what nobody would have seen, and lowering it what CKA cannot know', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page, FLOOR).selectOption('60%');
  await expect(line(page, FLOOR)).toContainText(
    'Nobody would have seen these in the last 30 days, nor a spoken request to close one of their tickets. Comments: 36 accepted, 2 rejected, 1 waiting, 4 posted without asking. Unmatched mentions: 5 linked, 6 dismissed, 3 open.',
  );
  await choice(page, FLOOR).selectOption('30%');
  await expect(line(page, FLOOR)).toContainText('CKA cannot say how many more it would show you, because it kept only what reached the line at the time. It may be many: every open ticket that scores 30% or more gets a proposal, after every meeting. From when the line was lower, it knows of these in the last 30 days. Comments: 36 accepted, 2 rejected, 1 waiting, 4 posted without asking. Unmatched mentions: 5 linked, 6 dismissed, 3 open.');
  state.counts = NONE;
  await choice(page, FLOOR).selectOption('25%');
  await expect(line(page, FLOOR)).not.toContainText('From when');
  await expect(line(page, FLOOR)).toContainText('It may be many: every open ticket that scores 25%');
  await choice(page, FLOOR).selectOption('60%');
  await expect(line(page, FLOOR)).toContainText('Nothing scored from 50% up to 60% in the last 30 days, so CKA cannot say what this would change.');
  state.counts = { ...NONE, mentions: COUNTS.mentions };
  await choice(page).selectOption('80%');
  await expect(line(page)).toContainText('No comment scored from 80% up to 90% in the last 30 days');
  await choice(page, FLOOR).selectOption('30%');
  await page.clock.runFor(600);
  await button(page, FLOOR).click();
  await expect(line(page, FLOOR).getByRole('status')).toHaveText('It was set to 30%.');
  expect(state.sent).toEqual([{ mentionFloor: 0.3, from: 0.5 }]);
});

test('nothing moves if the line is no longer where the page says', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  state.lines = { ...state.lines, mention: 0.7 };
  await choice(page).selectOption('80%'); // Meant to lower it from 90%, and would raise it.
  await expect(button(page)).toBeEnabled();
  await page.clock.runFor(600);
  await button(page).click();
  await expect(line(page).getByRole('alert')).toContainText('“Change to 80%” failed. It is elsewhere now.');
  expect(state.lines.mention).toBe(0.7);
});

test('when somebody else moves the line, what was chosen is forgotten', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page).selectOption('70%');
  await expect(button(page)).toBeEnabled();
  await later(page);
  await expect(choice(page)).toHaveValue('0.7'); // Reading the lines again is not a move.
  state.lines = { ...state.lines, mention: 0.8 };
  await later(page);
  await expect(line(page)).toContainText('To comment without asking: 80%');
  await expect(choice(page)).toHaveValue('');
  await expect(button(page)).toBeDisabled();
});

test('a choice that the other line has passed cannot be sent', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page).selectOption('55%');
  await expect(button(page)).toBeEnabled();
  state.lines = { ...state.lines, mentionFloor: 0.6 };
  await later(page);
  await expect(button(page)).toBeDisabled();
  await expect(line(page)).not.toContainText('in the last 30 days');
});

test('a move whose reply is lost is not called a failure once the line has moved', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page).selectOption('70%');
  await expect(button(page)).toBeEnabled();
  await page.route(/\/api\/thresholds$/, (route) => (route.request().method() === 'PUT' ? route.abort() : route.fallback()));
  await page.clock.runFor(600);
  await button(page).click();
  await expect(line(page).getByRole('alert')).toContainText('“Change to 70%” failed.');
  await expect(button(page)).toBeDisabled(); // Nobody presses it again without looking again.
  await later(page);
  await expect(line(page).getByRole('alert')).toBeVisible();
  state.lines = { ...state.lines, mention: 0.7 };
  await later(page);
  await expect(line(page).getByRole('alert')).toHaveCount(0);
  await expect(line(page).getByRole('status')).toHaveText('It was set to 70%.');
});

test('a refusal says why, for a look and for a move', async ({ page }) => {
  const state = await backEnd(page);
  await open(page, '/triage');
  await choice(page).selectOption('70%');
  await expect(button(page)).toBeEnabled();
  state.refused = 'The line is at 0.8 now, not 0.9.';
  await page.clock.runFor(600);
  await button(page).click();
  await expect(line(page).getByRole('alert')).toContainText('“Change to 70%” failed. The line is at 0.8 now, not 0.9.');
  await choice(page).selectOption('75%');
  await expect(line(page)).toContainText('The line is at 0.8 now, not 0.9. Choose again to ask again.');
  await expect(button(page)).toBeDisabled();
  state.refused = '';
  await choice(page).selectOption('75%'); // The same place as before.
  await expect(line(page)).toContainText('Comments that scored from 75% up to 90%');
  await expect(line(page)).not.toContainText('Choose again');
});

test('only somebody who may move a line is shown them', async ({ page }) => {
  await signedInAs(page, 'APPROVER', undefined, ['GET /api/thresholds']);
  await open(page, '/triage');
  await expect(page.getByRole('region', { name: 'Unmatched mentions' })).toBeVisible();
  await expect(section(page)).toHaveCount(0);
});
