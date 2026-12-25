import { expect, type Page, test } from '@playwright/test';

const BACK_END = 'http://localhost:8280';

async function signInAs(page: Page, who: 'viewer' | 'approver' | 'administrator') {
  await page.goto('/');
  await page.getByRole('link', { name: 'Sign in' }).click();
  await page.locator(`a[href$="/oauth2/authorization/${who}"]`).click();
  await expect(page.locator('[data-signed-in-as]')).toContainText(`${who}@example.com (${who})`);
  await page.getByRole('link', { name: 'Triage' }).click();
}
const card = (page: Page, ticket: string) => page.getByRole('article', { name: `Comment on ticket ${ticket}` });

test('an approver accepts a comment, has a failed one tried again, and signs out', async ({ page }, { project }) => {
  const mine = card(page, project.metadata.ticket);
  await signInAs(page, 'approver');
  await mine.getByRole('button', { name: 'Accept' }).click();
  await expect(mine.getByRole('status')).toHaveText('Comment posted. Accepted by approver@example.com.');

  const failed = card(page, project.metadata.failed);
  // The back end says that an approver may do one of these and not the other.
  await expect(failed.getByRole('button')).toHaveText(['Try again']);
  await failed.getByRole('button').click();
  await expect(failed.getByRole('status')).toHaveText('Comment posted. CKA decided this by itself.');

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  await expect(page.getByRole('article')).toHaveCount(0);
});

test('a viewer reads the proposals and has no buttons, and is refused if they had', async ({ page }) => {
  await signInAs(page, 'viewer');
  await expect(card(page, '151')).toContainText('the polling one is still going red');
  await expect(page.getByText('An approver can accept or reject them.')).toBeVisible();
  await expect(page.getByRole('main').getByRole('button')).toHaveCount(0);

  // The page now believes that they are an approver. The back end does not.
  await page.route(`${BACK_END}/api/me`, async (route) => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), may: ['POST /api/actions/accept'] } });
  });
  await page.reload();
  await card(page, '151').getByRole('button', { name: 'Accept' }).click();
  await expect(page.getByRole('main').getByRole('alert')).toContainText('Your access does not allow this.');
  await expect(card(page, '151').getByRole('button', { name: 'Accept' })).toBeVisible();
});

test('an administrator dismisses a mention, and it does not come back', async ({ page }, { project }) => {
  await signInAs(page, 'administrator');
  const mentions = page.getByRole('region', { name: 'Unmatched mentions' });
  const mine = mentions.getByRole('article').filter({ hasText: `whatever ${project.name} meant` });
  await mine.getByRole('button', { name: 'Dismiss' }).click();
  await expect(mine.getByRole('status')).toHaveText('Dismissed by administrator@example.com.');

  await page.reload();
  await expect(mentions).toBeVisible();
  await expect(mentions.getByText('Loading…')).toHaveCount(0);
  await expect(mine).toHaveCount(0); // The other browser's may still be there.
});
