import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';
import type { Trial } from '../lib/api';
import { me, open, type Role, signedInAs } from './people';

const BACK_END = 'http://localhost:8180';
const TRIAL = `${BACK_END}/api/trial`;
const NOW = new Date('2026-12-22T10:06:00Z');
const EXAMPLE: Trial = JSON.parse(readFileSync('../backend/src/test/resources/api/trial.json', 'utf8'));

test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date(NOW.getTime() - 1_000) });
  await page.clock.pauseAt(NOW);
});

const section = (page: Page, name: string) => page.getByRole('region', { name });
const meeting = (page: Page, name: string) => section(page, 'Meetings in the trial').getByRole('article', { name });

const why = ({ on, known }: Trial['mode']) =>
  !on ? null : known ? 'Trial mode is on' : 'CKA cannot tell whether trial mode is on';

/** A back end that remembers the switch and the lists. */
async function backEnd(page: Page, on: boolean, role: Role = 'ADMINISTRATOR') {
  const state = { trial: structuredClone(EXAMPLE), sent: [] as unknown[] };
  state.trial.mode.on = on;
  await page.route(`${BACK_END}/api/me`, (route) => route.fulfill({ json: { ...me(role), trialMode: why(state.trial.mode) } }));
  await page.route(TRIAL, (route) => {
    if (route.request().method() === 'PUT') {
      state.sent.push(route.request().postDataJSON());
      state.trial.mode = { on: route.request().postDataJSON().on, known: true, changedAt: NOW.toISOString(), changedBy: 'Pat' };
    }
    return route.request().method() === 'OPTIONS' ? route.continue() : route.fulfill({ json: state.trial });
  });
  await page.route(`${TRIAL}/meetings/*/tickets`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    const { tickets } = route.request().postDataJSON();
    state.sent.push(tickets);
    const [standUp] = state.trial.meetings;
    standUp.listed = { tickets: tickets.map((ticket: string) => ticket.replace('#', '')), by: 'Pat', at: NOW.toISOString() };
    standUp.wouldHaveDone = [{ workItemId: '7', type: 'COMMENT', withoutAsking: true, confidence: 0.95 }];
    return route.fulfill({ json: standUp });
  });
  return state;
}

const MEETING = '/meetings/01a29d20-56c0-7000-8000-000000000001';
for (const path of ['/', '/triage', '/trial', MEETING]) {
  test(`${path} says that trial mode is on, and says nothing when it is off`, async ({ page }) => {
    const state = await backEnd(page, true);
    await open(page, path);
    await expect(page.getByRole('note')).toContainText('Trial mode is on. CKA changes no ticket.');

    state.trial.mode.on = false;
    await page.clock.runFor(3_000);
    await expect(page.getByRole('note')).toHaveCount(0);
  });
}

test('an administrator switches it, having read what that does', async ({ page }) => {
  const state = await backEnd(page, false);
  await open(page, '/trial');
  await expect(section(page, 'Trial mode')).toContainText('CKA stops changing tickets.');

  await page.getByRole('button', { name: 'Switch on' }).click();

  await expect(section(page, 'Trial mode')).toContainText('Pat switched it on just now');
  await expect(page.getByRole('note')).toBeVisible();
  await expect(section(page, 'Trial mode')).toContainText('Nothing is ever posted about a meeting that was in the trial.');
  expect(state.sent).toEqual([{ on: true }]);
  await expect(section(page, 'Trial mode')).not.toContainText('no longer says');
});

test('says so when CKA cannot tell whether it is on', async ({ page }) => {
  const state = await backEnd(page, true);
  state.trial.mode = { on: true, known: false, changedAt: null, changedBy: null };
  await open(page, '/trial');
  await expect(section(page, 'Trial mode')).toContainText('no longer says whether it was, so CKA changes no ticket');
  await expect(page.getByRole('note')).toContainText('CKA cannot tell whether trial mode is on. CKA changes no ticket.');
});

test('an approver lists tickets but switches nothing, and a viewer does neither', async ({ page }) => {
  await signedInAs(page, 'APPROVER');
  await open(page, '/trial');
  await expect(page.getByRole('button', { name: /^Switch/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Save the list: Stand-up' })).toBeVisible();

  await signedInAs(page, 'VIEWER');
  await open(page, '/trial');
  await expect(page.getByRole('button', { name: /^(Switch|Save)/ })).toHaveCount(0);
  await expect(page.getByRole('textbox')).toHaveCount(0);
});

test('what CKA would have done appears only once the list is saved', async ({ page }) => {
  const state = await backEnd(page, true);
  await open(page, '/trial');
  const standUp = meeting(page, 'Stand-up');
  await expect(standUp).not.toContainText('Found by');
  await expect(standUp.getByRole('button')).toBeDisabled();

  await standUp.getByRole('textbox').fill('#7 and 9.');
  await expect(standUp).toContainText('This will be saved: #7, 9');
  await standUp.getByRole('button').click();

  await expect(standUp.getByRole('list', { name: 'Found by both' })).toContainText('Ticket 7CKA would comment by itself (95% sure)');
  await expect(standUp.getByRole('list', { name: 'Missed by CKA' })).toContainText('Ticket 9');
  await expect(standUp.getByRole('button')).toHaveCount(0);
  expect(state.sent).toEqual([['#7', '9']]);
});

test('a meeting that discussed no ticket can be listed too', async ({ page }) => {
  const state = await backEnd(page, true);
  await open(page, '/trial');
  await page.getByRole('checkbox').check();
  await meeting(page, 'Stand-up').getByRole('button').click();
  await expect(meeting(page, 'Stand-up').getByRole('list', { name: 'Found by CKA only' })).toContainText('Ticket 7');
  expect(state.sent).toEqual([[]]);
});

test('compares by ticket, and adds up only the meetings somebody listed', async ({ page }) => {
  await open(page, '/trial');
  const refinement = meeting(page, 'Sprint 14 refinement');
  await expect(refinement.getByRole('list', { name: 'Found by both' }).getByRole('listitem')).toHaveCount(1);
  await expect(refinement).toContainText('CKA would comment by itself (97% sure), and CKA would ask a person whether to close it');
  await expect(refinement.getByRole('list', { name: 'Missed by CKA' })).toHaveText('Ticket 160');
  await expect(section(page, 'Meetings in the trial')).toContainText(
    'Compared so far: 1 of 2 meetings. CKA found 1 of the 2 tickets people listed, and 1 that nobody listed.',
  );
});

test('a proposal from a trial says so, also when trial mode is off, and a failed one cannot be tried again', async ({ page }) => {
  const actions = JSON.parse(readFileSync('../backend/src/test/resources/api/actions.json', 'utf8'));
  await page.route(`${BACK_END}/api/actions*`, (route) => {
    const state = new URL(route.request().url()).searchParams.get('state');
    const shown = actions.filter((one: { state: string }) => !state || one.state === state);
    return route.fulfill({ json: shown.map((action: object) => ({ ...action, inTrial: true })) });
  });
  const mentions = JSON.parse(readFileSync('../backend/src/test/resources/api/unmatched-mentions.json', 'utf8'));
  await page.route(`${BACK_END}/api/unmatched-mentions`, (route) =>
    route.fulfill({ json: mentions.map((mention: object) => ({ ...mention, inTrial: true })) }),
  );
  await open(page, '/triage');

  await expect(section(page, 'Waiting for an answer')).toContainText('From a trial: an answer is only recorded');
  await expect(section(page, 'Failed').getByRole('button', { name: /^Dismiss/ })).toBeVisible();
  await expect(section(page, 'Failed').getByRole('button', { name: /^Try again/ })).toHaveCount(0);
  await page.getByRole('button', { name: /^Link to a ticket/ }).first().click();
  await expect(section(page, 'Unmatched mentions')).toContainText('comments on nothing, because this meeting was in a trial');
});

test('during a trial, accepting all leaves out the proposals from before it, which wait', async ({ page }) => {
  await backEnd(page, true);
  const [action] = JSON.parse(readFileSync('../backend/src/test/resources/api/actions.json', 'utf8'));
  const waiting = [1, 2].map((id) => ({
    ...action,
    id,
    workItemId: `${id}`,
    type: 'COMMENT',
    state: 'PENDING',
    decidedBy: null,
    decidedAt: null,
    error: null,
    inTrial: id === 2,
  }));
  const accepted: unknown[] = [];
  await page.route(`${BACK_END}/api/actions*`, (route) =>
    route.fulfill({ json: new URL(route.request().url()).searchParams.get('state') === 'FAILED' ? [] : waiting }),
  );
  await page.route(`${BACK_END}/api/actions/accept`, (route) => {
    if (route.request().method() === 'OPTIONS') return route.continue();
    accepted.push(route.request().postDataJSON());
    return route.fulfill({ json: [] });
  });
  await open(page, '/triage');

  await expect(page.getByRole('button', { name: /^Accept: comment on 1/ })).toBeDisabled();
  await expect(page.getByRole('button', { name: /^Reject: comment on 1/ })).toBeEnabled();
  await page.getByRole('button', { name: 'Accept 1 comment' }).click();
  await expect.poll(() => accepted).toEqual([{ ids: [2] }]);
});

test('Triage says that an accepted proposal from the trial is never posted', async ({ page }) => {
  const [action] = JSON.parse(readFileSync('../backend/src/test/resources/api/actions.json', 'utf8'));
  await page.route(`${BACK_END}/api/actions`, (route) =>
    route.fulfill({ json: [{ ...action, state: 'ACCEPTED_IN_TRIAL', decidedBy: 'Sam', decidedAt: NOW.toISOString(), error: null }] }),
  );
  await open(page, '/triage');
  await expect(section(page, 'Done and rejected')).toContainText(
    'Accepted by Sam. This meeting is part of a trial, so nothing is ever posted.',
  );
});
