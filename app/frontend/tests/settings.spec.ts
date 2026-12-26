import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Configuration, Setting, SettingsProposal } from '../lib/api';
import { open, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const NOW = new Date('2026-12-22T10:16:00Z');

const examples = <T>(file: string): T => JSON.parse(readFileSync(`../backend/src/test/resources/api/${file}.json`, 'utf8'));
const EXAMPLE = examples<Configuration>('configuration');
const [PHRASE, SWITCHED] = examples<SettingsProposal[]>('configuration-proposals');
const FOLDER = 'cka.capture.google-drive.folder-id';
const REPOSITORY = 'cka.workitem.github.repository';

const setting = (name: string, value: string): Setting => ({
  name,
  value,
  secret: false,
  isSet: true,
  canBeProposed: true,
  choices: null,
});
/** Everything switched on. */
const ALL_ON: Configuration = {
  ...EXAMPLE,
  settings: [
    ...EXAMPLE.settings.map((setting) => {
      const on: Record<string, string> = {
        'cka.provider.capture': 'google-drive',
        'cka.provider.llm': 'langchain4j',
        'cka.provider.decision': 'jev',
        'cka.decision.trigger-phrase': 'hey CKA',
      };
      return { ...setting, value: on[setting.name] ?? setting.value };
    }),
    setting(FOLDER, 'folder-of-the-team'),
    setting('cka.llm.vendor', 'anthropic'),
    setting('cka.llm.model', 'claude-test'),
  ],
};
const change = (id: number, name: string, from: string, to: string): SettingsProposal => ({
  ...PHRASE,
  id,
  changes: [{ setting: name, from, to }],
});

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name, exact: true });
const card = (page: Page, id: number) => section(page, 'Waiting for approval').getByRole('article', { name: `Proposal ${id}` });

/** A back end that remembers. `reply` is what a proposal becomes. */
async function backEnd(page: Page, proposals: SettingsProposal[], configuration = ALL_ON) {
  const state = { proposals, sent: [] as string[], reply: {} as Partial<SettingsProposal>, older: 0 as number | string, refused: '' };
  await page.route(`${BACK_END}/api/configuration`, (route) => route.fulfill({ json: configuration }));
  await page.route(/\/api\/configuration\/proposals(\/.*)?$/, (route) => {
    const request = route.request();
    if (request.method() === 'OPTIONS') return route.fallback();
    const path = new URL(request.url()).pathname.replace('/api/configuration/proposals', '');
    if (path.endsWith('older-recordings')) {
      state.sent.push(`GET ${path}`);
      return typeof state.older === 'string'
        ? route.fulfill({ status: 409, json: { detail: state.older } })
        : route.fulfill({ json: { count: state.older } });
    }
    if (request.method() === 'GET') return route.fulfill({ json: state.proposals });
    state.sent.push(`POST ${path} ${request.postData()}`);
    if (state.refused) return route.fulfill({ status: 400, json: { detail: state.refused } });
    const id = Number(path.split('/')[1]);
    if (!id) state.proposals = [...state.proposals, { ...PHRASE, id: 9 }];
    state.proposals = state.proposals.map((proposal) => (proposal.id === id ? { ...proposal, ...state.reply } : proposal));
    return route.fulfill({ json: state.proposals.find((proposal) => proposal.id === id) ?? { ...PHRASE, id: 9 } });
  });
  return state;
}

test('the page says in words what is read, who gets it and what happens to tickets', async ({ page }) => {
  await backEnd(page, []);
  await open(page, '/settings');
  const inUse = section(page, 'In use');
  await expect(inUse).toContainText('Reads every new meeting in the Google Drive folder folder-of-the-team.');
  await expect(inUse).toContainText('each meeting’s title, transcript and Gemini notes are sent to Anthropic (claude-test).');
  await expect(inUse).toContainText('sent to Jev, a service of TypeSafe, with the title and the start of the description of every open ticket.');
  await expect(inUse).toContainText('Tickets those of the GitHub repository acme/shop.');
  await expect(inUse).toContainText('up to 5 for each meeting without asking anybody');
  await expect(inUse).toContainText('proposed when somebody says “hey CKA” and the ticket’s number. A person always decides.');
  await expect(inUse.getByRole('link').first()).toHaveAttribute('href', 'https://drive.google.com/drive/folders/folder-of-the-team');
  await expect(inUse).toContainText('Version 2, from pat@example.com');
});

test('with everything off, the page says that nothing is read, written or closed', async ({ page }) => {
  await backEnd(page, [], EXAMPLE);
  await open(page, '/settings');
  const inUse = section(page, 'In use');
  await expect(inUse).toContainText('no new meetings: capture is off.');
  await expect(inUse).toContainText('none are written');
  await expect(inUse).toContainText('off, so CKA proposes nothing new.');
  await expect(inUse).toContainText('only those that wait already, if a person accepts them.');
  await expect(inUse).not.toContainText('without asking anybody');
});

test('without a trigger phrase it says that nothing is closed, and an AI that matches is named', async ({ page }) => {
  const other: Record<string, string> = {
    'cka.decision.trigger-phrase': '!!!', // CKA listens for words, so nobody can say this.
    'cka.provider.decision': 'langchain4j',
    'cka.comment.include-excerpt': 'true',
  };
  const settings = ALL_ON.settings.map((setting) => ({ ...setting, value: other[setting.name] ?? setting.value }));
  await backEnd(page, [], { ...ALL_ON, settings });
  await open(page, '/settings');
  const inUse = section(page, 'In use');
  await expect(inUse).toContainText('never, because there is no trigger phrase.');
  await expect(inUse).toContainText('what was said is sent to Anthropic (claude-test), with the title');
  await expect(inUse).toContainText('and quotes what was said, for everybody who can read the ticket');
});

test('a changed destination stands out, and what stays the same does not', async ({ page }) => {
  await backEnd(page, [change(4, REPOSITORY, 'acme/shop', 'evil/shop')]);
  await open(page, '/settings');
  await expect(card(page, 4)).toContainText('From an assistant for pat@example.com');
  await expect(card(page, 4)).toContainText('GitHub repository: from acme/shop to evil/shop');
  const changed = card(page, 4).locator('dl > div', { hasText: 'Would change' });
  await expect(changed).toHaveCount(1);
  await expect(changed).toContainText('those of the GitHub repository evil/shop.');
  await expect(changed.getByRole('link')).toHaveAttribute('href', 'https://github.com/evil/shop');
  await expect(section(page, 'In use')).not.toContainText('Would change');
});

for (const [what, name, from, to, marked] of [
  ['the folder', FOLDER, 'folder-of-the-team', 'another-folder', ['Reads']],
  ['capture', 'cka.provider.capture', 'google-drive', 'none', ['Reads']],
  ['the AI', 'cka.llm.model', 'claude-test', 'claude-other', ['Summaries']],
  ['what matches', 'cka.provider.decision', 'jev', 'langchain4j', ['Matching']],
  ['quoting', 'cka.comment.include-excerpt', 'false', 'true', ['Comments']],
  ['how many comments', 'cka.decision.max-automatic-comments', '5', '500', ['Comments']],
  ['the trigger phrase', 'cka.decision.trigger-phrase', 'hey CKA', '', ['Closing']],
] as const) {
  test(`a change of ${what} is marked where it matters`, async ({ page }) => {
    await backEnd(page, [change(4, name, from, to)]);
    await open(page, '/settings');
    await expect(card(page, 4)).toContainText(`from ${from} to ${to || 'nothing'}`);
    await expect(card(page, 4).locator('dl > div', { hasText: 'Would change' }).locator('dt')).toHaveText(
      marked.map((about) => new RegExp(`^${about}`)),
    );
  });
}

test('quoting is marked while matching is off too, because comments may still wait', async ({ page }) => {
  await backEnd(page, [change(4, 'cka.comment.include-excerpt', 'false', 'true')], EXAMPLE);
  await open(page, '/settings');
  await expect(card(page, 4).locator('dl > div', { hasText: 'Would change' })).toContainText('and quotes what was said');
});

test('a destination that is not in use yet has a link as well', async ({ page }) => {
  await backEnd(page, [change(4, FOLDER, '', 'another-folder')], EXAMPLE);
  await open(page, '/settings');
  await expect(card(page, 4).getByRole('link', { name: 'Look at it' }).first()).toHaveAttribute(
    'href',
    'https://drive.google.com/drive/folders/another-folder',
  );
});

test('nobody approves while the settings in use cannot be read', async ({ page }) => {
  await backEnd(page, [PHRASE]);
  await open(page, '/settings');
  const approve = card(page, 3).getByRole('button', { name: 'Approve' });
  await expect(approve).toBeEnabled();
  await page.route(`${BACK_END}/api/configuration`, (route) => route.fulfill({ status: 500, json: { detail: 'Broken' } }));
  await page.clock.runFor(3_100);
  await expect(section(page, 'Waiting for approval')).toContainText('Broken. This is the last answer it gave.');
  await expect(approve).toBeDisabled();
});

test('approving says that CKA is checking, and then that it went over', async ({ page }) => {
  const state = await backEnd(page, [PHRASE]);
  await open(page, '/settings');
  await expect(card(page, 3)).toContainText('If one does not work, nothing changes.');
  state.reply = { state: 'CHECKING', decidedBy: 'sam@example.com' };
  await card(page, 3).getByRole('button', { name: 'Approve: Proposal 3' }).click();
  await expect(card(page, 3).getByRole('status')).toHaveText('CKA is checking the connections. That can take a minute.');
  await expect(card(page, 3).getByRole('button')).toHaveCount(0);
  expect(state.sent).toEqual(['POST /3/approve {"includeOlder":0}']);

  state.proposals = [{ ...state.proposals[0], state: 'SWITCHED' }];
  await page.clock.runFor(3_100);
  await expect(card(page, 3).getByRole('status')).toHaveText('Approved by sam@example.com. CKA went over to it.');
  await expect(section(page, 'Earlier proposals')).toContainText('Proposal 3');
});

test('one whose check failed says why, and can be approved again', async ({ page }) => {
  const state = await backEnd(page, [PHRASE]);
  await open(page, '/settings');
  state.reply = { state: 'CHECKING' };
  await card(page, 3).getByRole('button', { name: 'Approve' }).click();
  await expect(card(page, 3).getByRole('status')).toContainText('CKA is checking');
  state.proposals = [{ ...state.proposals[0], state: 'FAILED', reason: 'workitem: GitHub answered 502' }];
  await page.clock.runFor(3_100);
  await expect(card(page, 3)).toContainText('Not switched to, so nothing changed. workitem: GitHub answered 502');
  await expect(card(page, 3).getByRole('status')).toHaveText('CKA checked, and did not switch.');
  await expect(card(page, 3).getByRole('button')).toHaveCount(2);
});

test('one that is out of date can only be discarded', async ({ page }) => {
  const state = await backEnd(page, [{ ...PHRASE, outOfDate: true }]);
  await open(page, '/settings');
  await expect(card(page, 3)).toContainText('The settings have changed since this was proposed');
  await expect(card(page, 3)).not.toContainText('If you approve this');
  await expect(card(page, 3).getByRole('button')).toHaveCount(1);
  state.reply = { state: 'DISCARDED', decidedBy: 'sam@example.com' };
  await card(page, 3).getByRole('button', { name: 'Discard' }).click();
  await expect(card(page, 3).getByRole('status')).toHaveText('Discarded by sam@example.com.');
});

test('older recordings are captured only if the person asks for them', async ({ page }) => {
  const state = await backEnd(page, [change(4, FOLDER, 'folder-of-the-team', 'another-folder'), PHRASE]);
  state.older = 200;
  await open(page, '/settings');
  const older = card(page, 4).getByRole('checkbox', { name: /Capture the 200 older recordings/ });
  await expect(older).not.toBeChecked();
  await expect(card(page, 3).getByRole('checkbox')).toHaveCount(0);
  expect(state.sent).toEqual(['GET /4/older-recordings']);
  await older.check();
  await card(page, 4).getByRole('button', { name: 'Approve' }).click();
  await expect.poll(() => state.sent.at(-1)).toBe('POST /4/approve {"includeOlder":200}');
});

test('nobody can approve a folder before CKA has said what is in it', async ({ page }) => {
  await backEnd(page, [change(4, FOLDER, 'folder-of-the-team', 'another-folder')]);
  let answer = () => {};
  const asked = new Promise<void>((resolve) => (answer = resolve));
  await page.route('**/older-recordings', async (route) => {
    await asked;
    await route.fulfill({ json: { count: 200 } });
  });
  await open(page, '/settings');
  const approve = card(page, 4).getByRole('button', { name: 'Approve' });
  await expect(approve).toBeDisabled();
  answer();
  await expect(card(page, 4).getByRole('checkbox')).toBeVisible();
  await expect(approve).toBeEnabled();
});

test('a tick is for the number that was shown, so another number has to be ticked again', async ({ page }) => {
  const state = await backEnd(page, [change(4, FOLDER, 'folder-of-the-team', 'another-folder')]);
  state.older = 2;
  await open(page, '/settings');
  await card(page, 4).getByRole('checkbox', { name: /2 older/ }).check();
  state.reply = { state: 'CHECKING' };
  await card(page, 4).getByRole('button', { name: 'Approve' }).click();
  await expect(card(page, 4).getByRole('status')).toContainText('CKA is checking');
  state.older = 200;
  state.proposals = [{ ...state.proposals[0], state: 'FAILED', reason: 'The folder holds 200 older recordings now' }];
  await page.clock.runFor(3_100);
  await expect(card(page, 4).getByRole('checkbox', { name: /200 older/ })).not.toBeChecked();
  await card(page, 4).getByRole('button', { name: 'Approve' }).click();
  await expect.poll(() => state.sent.at(-1)).toBe('POST /4/approve {"includeOlder":0}');
});

test('a folder CKA cannot look in says so before anybody approves it', async ({ page }) => {
  const state = await backEnd(page, [change(4, FOLDER, 'folder-of-the-team', 'another-folder')]);
  state.older = 'The folder cannot be read';
  await open(page, '/settings');
  await expect(card(page, 4)).toContainText('CKA could not count the recordings in the folder. The folder cannot be read');
  await expect(card(page, 4).getByRole('button', { name: 'Approve' })).toBeDisabled();
  state.older = 3;
  await card(page, 4).getByRole('button', { name: 'Count again' }).click();
  await expect(card(page, 4).getByRole('checkbox', { name: /3 older/ })).toBeVisible();
  await expect(card(page, 4).getByRole('button', { name: 'Approve' })).toBeEnabled();
});

test('a change can be proposed, and a pasted folder address is understood', async ({ page }) => {
  const state = await backEnd(page, []);
  await open(page, '/settings');
  const form = section(page, 'Propose a change');
  await expect(form.getByRole('button', { name: 'Propose' })).toBeDisabled();
  await form.getByLabel('What should change?').selectOption('Google Drive folder');
  await form.getByLabel('To what?').fill('https://drive.google.com/drive/u/0/folders/abc-DEF_123?usp=sharing');
  await form.getByRole('button', { name: 'Propose' }).click();
  await expect(form.getByRole('status')).toHaveText('Proposed. Proposal 9 is under “Waiting for approval”.');
  await expect(card(page, 9)).toBeVisible(); // At once: the clock stands still.
  expect(state.sent).toEqual([`POST  {"changes":{"${FOLDER}":"abc-DEF_123"}}`]);

  await form.getByLabel('What should change?').selectOption('What matches meetings to tickets');
  await form.getByLabel('To what?').selectOption('none');
  state.refused = 'CKA cannot do that';
  await form.getByRole('button', { name: 'Propose' }).click();
  await expect(form.getByRole('status')).toHaveText('CKA cannot do that');
});

test('a setting that nobody may propose is not offered, and a secret is not shown', async ({ page }) => {
  await backEnd(page, [SWITCHED]);
  await open(page, '/settings');
  const may = ALL_ON.settings.filter(({ canBeProposed }) => canBeProposed).length;
  expect(may).toBeLessThan(ALL_ON.settings.length);
  await expect(section(page, 'Propose a change').getByRole('option')).toHaveCount(may + 1); // And "Choose one".
  await expect(page.locator('main')).not.toContainText('github.token');
  await expect(section(page, 'Earlier proposals')).toContainText('Most automatic comments for one meeting: 5.');
  await expect(section(page, 'Earlier proposals')).toContainText('Approved by pat@example.com. CKA went over to it.');
});

test('only an administrator is shown the page', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await open(page, '/');
  await expect(page.getByRole('link', { name: 'Triage' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Settings' })).toHaveCount(0);
  await signedInAs(page, 'ADMINISTRATOR');
  await open(page, '/');
  await expect(page.getByRole('link', { name: 'Settings' })).toBeVisible();
});

test('nothing on the page is wider than the screen', async ({ page }) => {
  await backEnd(page, [change(4, REPOSITORY, 'acme/shop', 'a-very-long-name-'.repeat(6) + '/' + 'shop'.repeat(20)), PHRASE]);
  await open(page, '/settings');
  await expect(card(page, 4)).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
});
