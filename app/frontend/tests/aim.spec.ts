import { readFileSync } from 'node:fs';
import { expect, type Page, test } from '@playwright/test';

// With a real clock, unlike the other tests: this is about a phone that does things late.

const BACK_END = 'http://localhost:8180';
const ACTIONS = JSON.parse(readFileSync('../backend/src/test/resources/api/actions.json', 'utf8'));
const COMMENT = { ...ACTIONS[0], type: 'COMMENT', error: null, decidedBy: null, decidedAt: null };
const NEW = '[aria-label^="Accept: comment on 160"]';

/** Keeps the page from doing anything else for longer than a wrong press is ignored, from when the new button is there. */
const busy = (page: Page, from: 'before the move is shown' | 'once it is shown') =>
  page.evaluate(
    ([button, from]) =>
      new Promise<void>((resolve) => {
        const work = () => {
          for (const end = performance.now() + 900; performance.now() < end; );
          document.querySelector('h1')!.before(document.createElement('hr')); // Another change does not make the first one old.
          resolve();
        };
        new MutationObserver((_, watch) => {
          if (!document.querySelector(button)) return;
          watch.disconnect();
          if (from === 'once it is shown') requestAnimationFrame(() => setTimeout(work));
          else work();
        }).observe(document.body, { childList: true, subtree: true });
      }),
    [NEW, from],
  );

for (const from of ['before the move is shown', 'once it is shown'] as const) {
  test(`a press where another button was a moment ago does nothing on a phone that is busy ${from}`, async ({ page }) => {
    const failed = { ...COMMENT, id: 10, workItemId: '138', state: 'FAILED', error: 'No answer' };
    const waiting = [{ ...COMMENT, id: 11, workItemId: '142', state: 'PENDING' }];
    const sent: string[] = [];
    page.on('request', (request) => request.method() === 'POST' && sent.push(request.url()));
    await page.route(`${BACK_END}/api/actions?state=PENDING*`, (route) => route.fulfill({ json: waiting }));
    await page.route(`${BACK_END}/api/actions?state=FAILED*`, (route) => route.fulfill({ json: [failed] }));
    await page.goto('/triage');
    const retry = page.getByRole('button', { name: /^Try again: comment on 138/ });
    await retry.scrollIntoViewIfNeeded();
    await expect(page.getByText('Loading…')).toHaveCount(0);

    // The new proposal's button goes where Try again was, however the page is laid out.
    const { x, y } = (await retry.boundingBox())!;
    const top = y + (await page.evaluate(() => scrollY));
    await page.addStyleTag({ content: `* { overflow-anchor: none } ${NEW} { position: absolute; top: ${top}px; left: ${x}px }` });
    const wasBusy = busy(page, from);
    await page.waitForTimeout(600); // What moved while the page was loading is long ago.
    waiting.push({ ...COMMENT, id: 20, workItemId: '160', state: 'PENDING' });
    if (from === 'before the move is shown') await wasBusy;
    else {
      const answer = await page.waitForResponse(/state=PENDING/);
      await answer.finished();
      await page.waitForTimeout(300); // Pressed while the page is busy, and handed over when it is not.
    }
    await page.mouse.click(x + 5, y + 5);
    await wasBusy;
    await page.waitForTimeout(200);
    expect(sent).toEqual([]);

    await page.waitForTimeout(600);
    await page.mouse.click(x + 5, y + 5);
    await expect.poll(() => sent).toEqual([`${BACK_END}/api/actions/accept`]);
  });
}
