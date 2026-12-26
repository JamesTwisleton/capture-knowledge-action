import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Prompt } from '../lib/api';
import { open, seen, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const EXAMPLES: Prompt[] = JSON.parse(readFileSync('../backend/src/test/resources/api/prompts.json', 'utf8'));
const V1 = 'Who is blocked?';
const V2 = 'Who is blocked, and what changed since yesterday?';

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date('2026-12-22T10:15:59Z') });
  await page.clock.pauseAt(new Date('2026-12-22T10:16:00Z'));
});

const card = (page: Page, name = 'Stand-up') => page.getByRole('article', { name, exact: true });
const another = (page: Page) => card(page, 'A prompt for another meeting');
const field = (page: Page) => page.getByRole('textbox', { name: 'What to tell the AI model' });
const button = (page: Page, name: string | RegExp) => page.getByRole('main').getByRole('button', { name });
/** Time for the next answer, and for a press to count again. */
const later = async (page: Page) => {
  await page.clock.runFor(3_000);
  await page.waitForTimeout(150);
  await page.clock.runFor(600);
};

/** A back end that remembers. With `refused` it says no, and with `lost` it saves and never says so. */
async function backEnd(page: Page) {
  const state = { prompts: [...EXAMPLES], sent: [] as unknown[], refused: '', lost: false, slow: undefined as Promise<void> | undefined };
  const save = ({ contentType, instructions }: Prompt) => {
    const version = state.prompts.filter((prompt) => prompt.contentType === contentType).length + 1;
    const saved = { contentType, version, instructions };
    state.prompts = [saved, ...state.prompts];
    return saved;
  };
  await page.route(`${BACK_END}/api/prompts`, async (route) => {
    const request = route.request();
    if (request.method() === 'OPTIONS') return route.fallback();
    if (request.method() === 'GET') return route.fulfill({ json: state.prompts });
    state.sent.push(request.postDataJSON());
    if (state.refused) return route.fulfill({ status: 500, json: { detail: state.refused } });
    const saved = save(request.postDataJSON());
    await state.slow;
    return state.lost ? route.abort() : route.fulfill({ status: 201, json: saved });
  });
  return { state, save };
}

async function edit(page: Page) {
  await open(page, '/prompts');
  await button(page, 'Edit: Stand-up').click();
  await expect(field(page)).toBeFocused();
  await page.clock.runFor(600);
}

test('each prompt shows the text in use, and its earlier versions when asked', async ({ page }) => {
  await open(page, '/prompts');
  await expect(card(page)).toContainText('Version 2 is in use, for meetings with exactly this name.');
  await expect(card(page).getByText(V2)).toBeVisible();
  await expect(card(page).getByText(V1, { exact: true })).toBeHidden();
  await card(page).getByText('Earlier versions (1)').click();
  await expect(card(page).getByText(V1, { exact: true })).toBeVisible();
  await expect(card(page, 'Design review').getByText('Earlier versions')).toHaveCount(0);
});

test('General is said to be for every meeting without a prompt of its own', async ({ page }) => {
  const { state } = await backEnd(page);
  state.prompts = [{ contentType: 'General', version: 1, instructions: 'Summarise this.' }];
  await open(page, '/prompts');
  await expect(card(page, 'General')).toContainText('Version 1 is in use, for every meeting without a prompt of its own.');
});

test('an edit is saved as the next version, word for word, and the last text is kept', async ({ page }) => {
  const { state } = await backEnd(page);
  await edit(page);
  await expect(field(page)).toHaveValue(V2);
  await expect(button(page, 'Save')).toBeDisabled(); // Nothing has changed.
  await expect(card(page)).toContainText('Saving counts from the next summary. It changes no note that is already written');
  await expect(card(page)).toContainText('Sent to the AI model with the transcript of each meeting that uses it');

  await field(page).fill('  Who is stuck?\n\n- One line each \n');
  await button(page, 'Save').click();
  await expect(card(page).getByRole('status')).toHaveText('Saved as version 3. The next summary uses it.');
  await expect(card(page).getByRole('status')).toBeFocused();
  expect(state.sent).toEqual([{ contentType: 'Stand-up', instructions: '  Who is stuck?\n\n- One line each \n' }]);
  await expect(card(page)).toContainText('Version 3 is in use');
  await card(page).getByText('Earlier versions (2)').click();
  await expect(card(page).getByRole('group', { name: 'Version 2' })).toContainText(V2);
});

test('an earlier text is put back by saving it again', async ({ page }) => {
  const { state } = await backEnd(page);
  await open(page, '/prompts');
  await card(page).getByText('Earlier versions (1)').click();
  await later(page);
  await button(page, 'Use this text again: version 1 of Stand-up').click();
  await expect(field(page)).toHaveValue(V1);
  await expect(button(page, /^Use this text again/)).toHaveCount(0); // It would throw away what is being written.
  await page.clock.runFor(600);
  await button(page, 'Save').click();
  await expect(card(page).getByRole('status')).toHaveText('Saved as version 3. The next summary uses it.');
  expect(state.sent).toEqual([{ contentType: 'Stand-up', instructions: V1 }]);
});

test('the editor and what became of it are on the screen, however long the prompts are', async ({ page }) => {
  const { state } = await backEnd(page);
  const long = (word: string) => Array.from({ length: 60 }, (_, i) => `- ${word} ${i}`).join('\n');
  state.prompts = [3, 2, 1].map((version) => ({ contentType: 'Stand-up', version, instructions: long(`v${version}`) }));
  await open(page, '/prompts');
  await card(page).getByText('Earlier versions (2)').click();
  await later(page);
  await button(page, 'Use this text again: version 1 of Stand-up').click();
  await expect(field(page)).toBeFocused();
  await expect(field(page)).toBeInViewport({ ratio: 0.5 });
  await page.clock.runFor(600);
  await field(page).fill(`${long('mine')}\n${long('mine')}`);
  await button(page, 'Save').click();
  await expect(card(page).getByRole('status')).toContainText('Saved as version 4.');
  await expect(card(page).getByText('- mine 59')).toBeVisible(); // The longer text is there.
  await page.clock.runFor(100);
  await expect.poll(() => seen(card(page).getByRole('status'))).toBe(true);

  // A new one gets a card of its own, which must not push the answer away.
  await page.clock.runFor(600);
  await button(page, 'Add a prompt').click();
  await another(page).getByRole('combobox').fill('Retro');
  await field(page).fill(long('new'));
  await page.clock.runFor(600);
  await button(page, 'Save').click();
  await expect(card(page, 'Retro')).toBeVisible();
  await page.clock.runFor(100);
  await expect(another(page).getByRole('status')).toContainText('Saved.');
  await expect.poll(() => seen(another(page).getByRole('status'))).toBe(true);
});

test('“Saved” goes once somebody else has saved a newer one', async ({ page }) => {
  const { save } = await backEnd(page);
  await edit(page);
  await field(page).fill('Mine');
  await button(page, 'Save').click();
  await expect(card(page).getByRole('status')).toContainText('Saved as version 3.');
  save({ contentType: 'Stand-up', version: 0, instructions: 'Theirs' });
  await later(page);
  await expect(card(page)).toContainText('Version 4 is in use');
  await expect(card(page).getByRole('status')).toBeEmpty();

  await button(page, 'Add a prompt').click();
  await another(page).getByRole('combobox').fill('Retro');
  await field(page).fill('What went well?');
  await page.clock.runFor(600);
  await button(page, 'Save').click();
  await expect(another(page).getByRole('status')).toContainText('Saved.');
  save({ contentType: 'Retro', version: 0, instructions: 'Theirs' });
  await later(page);
  await expect(card(page, 'Retro')).toContainText('Version 2 is in use');
  await expect(another(page).getByRole('status')).toBeEmpty();
});

test('an earlier text that is the same as the one in use says so', async ({ page }) => {
  const { state } = await backEnd(page);
  state.prompts = [V1, V2, V1].map((instructions, i) => ({ contentType: 'Stand-up', version: 3 - i, instructions }));
  await open(page, '/prompts');
  await card(page).getByText('Earlier versions (2)').click();
  await later(page);
  await button(page, 'Use this text again: version 1 of Stand-up').click();
  await expect(card(page).getByRole('alert')).toHaveText('This text is in use now, as version 3.');
  await expect(button(page, 'Save')).toBeDisabled();
});

test('a new prompt whose reply was lost says that it is in use, and the next one starts with nothing said', async ({ page }) => {
  const { state } = await backEnd(page);
  state.lost = true;
  page.on('dialog', () => expect('asked').toBe('not asked')); // It was saved, so there is nothing to lose.
  await open(page, '/prompts');
  await button(page, 'Add a prompt').click();
  await another(page).getByRole('combobox').fill('Retro');
  await field(page).fill('What went well?');
  await button(page, 'Save').click();
  await expect(another(page).getByRole('alert')).toContainText('Saving failed.');
  await later(page);
  await expect(another(page).getByRole('alert')).toHaveText('This text is in use now, as version 1.');
  await page.clock.runFor(600);
  await button(page, 'Cancel').click();

  state.lost = false;
  await page.clock.runFor(600);
  await button(page, 'Add a prompt').click();
  await another(page).getByRole('combobox').fill('Planning');
  await field(page).fill('What was planned?');
  await page.clock.runFor(600);
  await button(page, 'Save').click();
  await expect(another(page).getByRole('status')).toContainText('Saved.');
  await page.clock.runFor(600);
  await button(page, 'Add a prompt').click();
  await expect(another(page).getByRole('status')).toBeEmpty();
});

test('a text of nothing but spaces cannot be saved', async ({ page }) => {
  await edit(page);
  await field(page).fill(' \n ');
  await expect(button(page, 'Save')).toBeDisabled();
});

test('Cancel saves nothing, and asks before it throws words away', async ({ page }) => {
  const { state } = await backEnd(page);
  const asked: string[] = [];
  let answer = false;
  page.on('dialog', (dialog) => {
    asked.push(dialog.message());
    return answer ? dialog.accept() : dialog.dismiss();
  });
  await edit(page);
  await button(page, 'Cancel').click();
  await expect(field(page)).toHaveCount(0);
  expect(asked).toEqual([]); // Nothing was written.

  await page.clock.runFor(600);
  await button(page, 'Edit: Stand-up').click();
  await field(page).fill('Mine');
  await page.clock.runFor(600);
  await button(page, 'Cancel').click();
  await expect(field(page)).toHaveValue('Mine');
  answer = true;
  await button(page, 'Cancel').click();
  await expect(field(page)).toHaveCount(0);
  expect(asked).toEqual(['Throw away what you wrote?', 'Throw away what you wrote?']);
  await expect(card(page).getByText(V2)).toBeVisible();
  expect(state.sent).toEqual([]);
});

test('what is being written stays when the list is read again, and somebody else’s save is shown beside it', async ({ page }) => {
  const { save } = await backEnd(page);
  await edit(page);
  await field(page).fill('Mine');
  await later(page);
  await expect(field(page)).toHaveValue('Mine');
  await expect(card(page).getByRole('alert')).toHaveCount(0);

  save({ contentType: 'Stand-up', version: 0, instructions: 'Theirs' });
  await later(page);
  await expect(field(page)).toHaveValue('Mine');
  await expect(card(page).getByRole('alert')).toHaveText(
    'Version 3 was saved while you were editing, and is below. Saving yours puts it in use instead.',
  );
  await expect(card(page).getByText('Theirs', { exact: true })).toBeVisible();
});

test('a refused save says why and keeps the text', async ({ page }) => {
  const { state } = await backEnd(page);
  state.refused = 'The disk is full';
  await edit(page);
  await field(page).fill('Mine');
  await button(page, 'Save').click();
  await expect(card(page).getByRole('alert')).toHaveText(
    'Saving failed. The disk is full. If it was saved after all, this will say so soon.',
  );
  await expect(field(page)).toHaveValue('Mine');
  await expect(button(page, 'Save')).toBeEnabled();
});

test('a save whose reply was lost says that it is in use, and is not saved twice', async ({ page }) => {
  const { state } = await backEnd(page);
  state.lost = true;
  await edit(page);
  await field(page).fill('Mine');
  await button(page, 'Save').click();
  await expect(card(page).getByRole('alert')).toContainText('Saving failed. Cannot connect to the back end.');
  await later(page);
  await expect(card(page).getByRole('alert')).toHaveText('This text is in use now, as version 3.');
  await expect(button(page, 'Save')).toBeDisabled();
});

test('a double press saves once', async ({ page }) => {
  const { state } = await backEnd(page);
  await edit(page);
  await field(page).fill('Mine');
  let answer = () => {};
  state.slow = new Promise((resolve) => (answer = resolve));
  await button(page, 'Save').dblclick();
  await expect(field(page)).not.toBeEditable(); // What was typed now would be lost.
  await later(page); // The list may have it before the reply comes.
  await expect(card(page).getByRole('alert')).toHaveCount(0);
  answer();
  await expect(card(page).getByRole('status')).toContainText('Saved as version 3.');
  expect(state.sent).toHaveLength(1);
});

test('a prompt for another meeting needs a name that has none', async ({ page }) => {
  const { state } = await backEnd(page);
  await page.route(`${BACK_END}/api/meetings`, (route) =>
    route.fulfill({ json: ['Planning', 'Unknown', 'Stand-up', 'Planning'].map((contentType, i) => ({ chainId: `${i}`, contentType })) }),
  );
  await open(page, '/prompts');
  await button(page, 'Add a prompt').click();
  const name = another(page).getByRole('combobox', { name: 'The meeting’s name' });
  await expect(name).toBeFocused();
  await expect(another(page)).toContainText('Exactly as it is in the calendar, capital letters too');
  // Those of recent meetings that have no prompt.
  await expect(another(page).locator('option')).toHaveCount(1);
  await expect(another(page).locator('option')).toHaveAttribute('value', 'Planning');

  await field(page).fill('What was planned?');
  await expect(button(page, 'Save')).toBeDisabled();
  await name.fill(' Stand-up ');
  await expect(another(page)).toContainText('Stand-up has a prompt already, which is below. Copy what you want to keep, cancel, and edit that one.');
  await expect(button(page, 'Save')).toBeDisabled();

  await name.fill(' Planning ');
  await button(page, 'Save').click();
  await expect(another(page).getByRole('status')).toHaveText('Saved. The next summary of a meeting called Planning uses it.');
  expect(state.sent).toEqual([{ contentType: 'Planning', instructions: 'What was planned?' }]);
  await expect(card(page, 'Planning')).toContainText('Version 1 is in use');
});

test('only somebody who may read the prompts is offered the page', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await page.goto('/');
  const pages = page.getByRole('navigation', { name: 'Pages' });
  await expect(page.locator('[data-signed-in-as]')).toContainText('pat@example.com');
  await expect(pages.getByRole('link')).toHaveText(['Status', 'Triage']);

  await page.unrouteAll();
  await page.goto('/');
  await pages.getByRole('link', { name: 'Prompts' }).click();
  await expect(card(page)).toBeVisible();
});

test('somebody who may read the prompts and not change them has no buttons', async ({ page }) => {
  await signedInAs(page, 'VIEWER', undefined, ['GET /api/prompts']);
  await open(page, '/prompts');
  await card(page).getByText('Earlier versions (1)').click();
  await expect(card(page).getByText(V1, { exact: true })).toBeVisible();
  await expect(page.getByRole('main').getByRole('button')).toHaveCount(0);
});

test('a prompt is shown as text, wraps, and an iPhone does not zoom in on the field', async ({ page }) => {
  const { state } = await backEnd(page);
  const instructions = `<img src=x onerror="document.title='ran'">\nsecond line ${'x'.repeat(400)}`;
  state.prompts = [{ contentType: 'y'.repeat(300), version: 1, instructions }];
  await open(page, '/prompts');
  const text = page.getByRole('main').getByText('<img src=x');
  await expect(text).toBeVisible();
  await expect(text).toHaveCSS('white-space', /^pre-wrap/);
  expect(await page.title()).not.toBe('ran');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await button(page, /^Edit/).click();
  await expect(field(page)).toHaveCSS('font-size', '16px');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

/** What a time limit does: every answer is a 401 until somebody signs in again. */
async function signOutAndIn(page: Page, back = 'sam@example.com') {
  await page.route(`${BACK_END}/api/me`, (route) => route.fulfill({ status: 401, json: { endedBecause: 'IDLE' } }));
  await later(page);
  await expect(page.getByRole('main').getByRole('alert')).toContainText('nobody used this page');
  await expect(field(page)).toHaveCount(0);
  await signedInAs(page, 'ADMINISTRATOR', back);
  await page.reload();
}

test('what somebody was writing when they were signed out is there when they sign in again', async ({ page }) => {
  const { state, save } = await backEnd(page);
  await edit(page);
  await field(page).fill('Half a thought');
  save({ contentType: 'Stand-up', version: 3, instructions: 'From a colleague' });
  await signOutAndIn(page);

  await expect(field(page)).toHaveValue('Half a thought');
  await expect(card(page)).toContainText('This is what you were writing. It is not saved yet.');
  await expect(card(page)).toContainText('Version 3 was saved while you were editing');
  await button(page, 'Save').click();
  await expect.poll(() => state.sent).toEqual([{ contentType: 'Stand-up', instructions: 'Half a thought' }]);
  await later(page);

  // Kept until then, and no longer.
  await page.reload();
  await expect(button(page, 'Edit: Stand-up')).toBeVisible();
  await expect(field(page)).toHaveCount(0);
});

test('a prompt that was saved, though the answer was lost, does not come back as unsaved', async ({ page }) => {
  const { save } = await backEnd(page);
  await edit(page);
  await field(page).fill('Half a thought');
  save({ contentType: 'Stand-up', version: 3, instructions: 'Half a thought' });
  await signOutAndIn(page);

  await expect(button(page, 'Edit: Stand-up')).toBeVisible();
  await expect(field(page)).toHaveCount(0);
});

test('a prompt for another meeting comes back too, with its name, and goes when it is given up', async ({ page }) => {
  await backEnd(page);
  await open(page, '/prompts');
  await button(page, 'Add a prompt').click();
  await another(page).getByLabel('The meeting’s name').fill('Retro');
  await field(page).fill('What went well?');
  await signOutAndIn(page);
  await expect(another(page).getByLabel('The meeting’s name')).toHaveValue('Retro');
  await expect(field(page)).toHaveValue('What went well?');

  page.once('dialog', (dialog) => dialog.accept());
  await page.clock.runFor(600);
  await button(page, 'Cancel').click();
  await page.reload();
  await expect(button(page, 'Add a prompt')).toBeVisible();
  await expect(field(page)).toHaveCount(0);
});

test('nobody else is shown what somebody was writing', async ({ page }) => {
  await backEnd(page);
  await edit(page);
  await field(page).fill('Half a thought');
  await signOutAndIn(page, 'pat@example.com');
  await expect(button(page, 'Edit: Stand-up')).toBeVisible();
  await expect(field(page)).toHaveCount(0);
});
