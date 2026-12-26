import { readFileSync } from 'node:fs';
import { expect, type Locator, type Page } from '@playwright/test';

export type Role = 'VIEWER' | 'APPROVER' | 'ADMINISTRATOR' | null;

const EVERYTHING: string[] = JSON.parse(readFileSync('../backend/src/test/resources/api/me.json', 'utf8')).may;
const SETTINGS = ['configuration', 'configuration/proposals', 'configuration/proposals/{id}', 'configuration/proposals/{id}/older-recordings', 'prompts', 'suggestions', 'thresholds', 'work-items'];
const APPROVING = ['actions/accept', 'actions/reject', 'actions/{id}/retry', 'captures/unstored/retry', 'failed-steps/{id}/retry'];

/** What each may ask for today. The back end decides, so a test of the page may give somebody more, or less. */
const may = (role: Role) =>
  EVERYTHING.filter((request) => {
    const [method, path] = request.replace('/api/', '').split(' ');
    if (role === 'ADMINISTRATOR' || path === 'me') return true;
    if (method === 'GET') return !!role && !SETTINGS.includes(path);
    return role === 'APPROVER' && APPROVING.includes(path);
  });

export const me = (role: Role, name = 'pat@example.com', more: string[] = []) => ({
  name,
  role,
  may: [...may(role), ...more],
  csrfToken: `token of ${name}`,
});

export const signedInAs = (page: Page, role: Role, name?: string, more?: string[]) =>
  page.route('http://localhost:8180/api/me', (route) => route.fulfill({ json: me(role, name, more) }));

/** Opens a page and waits as a person would, because a press just after the buttons have moved is ignored. */
export async function open(page: Page, path: string) {
  await page.goto(path);
  await expect(page.getByText('Loading…')).toHaveCount(0);
  await page.waitForTimeout(100); // What was in the last answer is drawn now.
  await page.clock.runFor(600);
}

/** Whether somebody can see it: on the screen, and with nothing over it, such as the bar at the top. */
export const seen = (thing: Locator) =>
  thing.evaluate((element) => {
    const { left, top, height } = element.getBoundingClientRect();
    return element.contains(document.elementFromPoint(left + 5, top + height / 2));
  });
