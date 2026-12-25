import { expect, type Page, test } from '@playwright/test';

const BACK_END = 'http://localhost:8180';
const MEETINGS = `${BACK_END}/api/meetings?limit=50`;
const CHAIN = '01a29d20-56c0-7000-8000-000000000001';
const MEETING = `/meetings/${CHAIN}`;
const NOTE = `${BACK_END}/api${MEETING}/note`;
const HISTORY = `${BACK_END}/api${MEETING}/chain`;

test.use({ timezoneId: 'UTC', locale: 'en-GB' });

// Stopped, so that the page's timers fire only when a test calls runFor.
test.beforeEach(async ({ page }) => {
  const now = new Date('2026-12-22T10:06:00Z');
  await page.clock.install({ time: new Date(now.getTime() - 1_000) });
  await page.clock.pauseAt(now);
});

const section = (page: Page, name: string) => page.getByRole('region', { name, exact: true });
const meeting = (page: Page, title: string) =>
  section(page, 'Meetings').getByRole('listitem').filter({ hasText: title });
const answer = (page: Page, url: string, json: unknown) => page.route(url, (route) => route.fulfill({ json }));

/** Opens a meeting whose note is this Markdown. */
async function openNote(page: Page, markdown: string) {
  await answer(page, NOTE, { title: 'Stand-up', markdown });
  await page.goto(MEETING);
  await expect(page.getByRole('heading', { level: 1, name: 'Stand-up' })).toBeVisible();
  return section(page, 'Note');
}

const row = (changes: object) => ({
  chainId: CHAIN,
  title: 'Stand-up',
  contentType: 'Unknown',
  sourceUri: 'https://drive.example/stand-up',
  capturedAt: '2026-12-22T09:00:00Z',
  state: 'STORED',
  actions: { pending: 0, applied: 0, failed: 0, rejected: 0 },
  unmatched: 0,
  ...changes,
});

test('lists each meeting, and how far it has got', async ({ page }) => {
  await page.goto('/');
  const refinement = meeting(page, 'Sprint 14 refinement');
  await expect(refinement).toContainText('Captured 24 minutes ago · Sprint Refinement');
  for (const count of ['2 waiting for an answer', '1 not matched to a ticket', '2 failed', '2 done', '1 rejected']) {
    await expect(refinement.getByText(count, { exact: true })).toBeVisible();
  }

  const standUp = meeting(page, 'Stand-up');
  await expect(standUp).toContainText('Note not written yet');
  await expect(standUp).not.toContainText(/Unknown|waiting|matched|failed|done|rejected/);
  await expect(standUp.getByRole('link')).toHaveCount(0);
});

test('says when there are no meetings, and when there may be more', async ({ page }) => {
  await answer(page, MEETINGS, []);
  await page.goto('/');
  await expect(section(page, 'Meetings')).toContainText('None captured yet.');

  await answer(page, MEETINGS, Array.from({ length: 50 }, (_, i) => row({ chainId: `${i}` })));
  await page.reload();
  await expect(section(page, 'Meetings')).toContainText('Only the newest 50 are listed.');
  await expect(section(page, 'Meetings').getByRole('listitem')).toHaveCount(50);
});

test('a meeting opens as its formatted note and its history, and leads back', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('link', { name: 'Sprint 14 refinement' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Sprint 14 refinement' })).toBeVisible();
  const note = section(page, 'Note');
  await expect(note.getByRole('heading', { name: 'Summary' })).toBeVisible();
  await expect(note.getByRole('listitem')).toHaveText('#142 is merged and can be closed.');
  await expect(note).not.toContainText('# Summary');

  await page.getByRole('link', { name: 'All meetings' }).click();
  await expect(meeting(page, 'Sprint 14 refinement')).toBeVisible();
});

test('the history says what happened, when, on what score, and who decided', async ({ page }) => {
  await page.goto(MEETING);
  const steps = section(page, 'What CKA did').getByRole('listitem');
  await expect(steps).toHaveCount(5);
  await expect(steps.nth(0)).toHaveCSS('display', 'list-item');
  await expect(steps.nth(0)).toHaveCSS('list-style-type', 'decimal');
  await expect(steps.nth(0)).toContainText(/^Content captured 22\/12\/2026, 09:41:12Captured "Sprint 14 refinement"/);
  await expect(steps.nth(0)).not.toContainText(/Scored|Decided|Model|Prompt/);
  await expect(steps.nth(1)).toContainText('Model: anthropic/claude-sonnet-5 · Prompt version 1');
  await expect(steps.nth(3)).toContainText('Scored 61%, against a line of 90%');
  await expect(steps.nth(3)).not.toContainText('Decided by');
  await expect(steps.nth(4)).toContainText('Action rejected');
  await expect(steps.nth(4)).toContainText('Decided by Sam');
});

test('the history says that an assistant read the meeting, and does not call it a decision', async ({ page }) => {
  const read = { step: 'READ_BY_ASSISTANT', recordedAt: '2026-12-22T10:05:00Z', detail: 'Read with read_meeting_note' };
  const nothing = { provider: null, model: null, confidence: null, threshold: null, promptVersion: null };
  await page.route('**/api/meetings/*/chain', (route) =>
    route.fulfill({ json: [{ ...read, ...nothing, decidedBy: 'an assistant for local' }] }),
  );
  await page.goto(MEETING);
  await expect(section(page, 'What CKA did').getByRole('listitem')).toHaveText(
    /^Read by assistant .*Read with read_meeting_noteRead by an assistant for local$/,
  );
});

test('a note as CKA writes it: its title once, its summary formatted, and the rest folded away', async ({ page }) => {
  const said = '[Tom]: yes, close handlers[0](event)\n# Ann: 2*3*4 <p>\n142. merged\n\n    __init__  \n149. open';
  const note = await openNote(
    page,
    '# Stand-up\n\nCapture type: [[Sprint Refinement]] · [Recording](https://drive.example/a)\n\n' +
      '# Summary\n\n## Items\n\n### Late\n\n- **#142** is done\n\n' +
      `# The platform's own summary\n\nTom:\nclose *it*\n\n# Transcript \n\n${said}\n`,
  );
  await expect(page.getByRole('heading', { name: 'Stand-up' })).toHaveCount(1);
  await expect(note.getByRole('heading', { level: 3 })).toHaveText('Summary');
  await expect(note.getByRole('heading', { level: 4 })).toHaveText('Items');
  await expect(note.getByRole('heading', { level: 5 })).toHaveText('Late');
  await expect(note.getByRole('heading', { level: 5 })).toHaveCSS('font-size', '15px');
  await expect(note.locator('strong')).toHaveText('#142');

  const transcript = note.locator('details').filter({ hasText: 'Transcript' });
  await expect(transcript.getByText('[Tom]')).toBeHidden();
  await transcript.getByText('Transcript', { exact: true }).click();
  expect(await transcript.getByText('[Tom]').innerText()).toBe(said);
  await note.getByText("The platform's own summary", { exact: true }).click();
  expect(await note.getByText('close *it*').innerText()).toBe('Tom:\nclose *it*');
});

test('a line of a summary that looks like the target of a link is still shown', async ({ page }) => {
  const note = await openNote(page, 'Decisions:\n\n[142]: closed\n\n- [Tom]: javascript:alert(1)\n\nSee [Tom].');
  for (const words of ['[142]: closed', '[Tom]: javascript:alert(1)', 'See [Tom].']) await expect(note).toContainText(words);
  await expect(note.locator('a')).toHaveCount(0);
});

test('ticket numbers in a summary are not counted on from the first', async ({ page }) => {
  const note = await openNote(page, '142. merged\n149. still open\n     1. blocked by\n     7. waiting for');
  const numbers = await note.getByRole('listitem').evaluateAll((items) => items.map((i) => (i as HTMLLIElement).value));
  expect(numbers).toEqual([142, 149, 1, 7]);
});

test('HTML in a note is shown as text, and never run', async ({ page }) => {
  const note = await openNote(
    page,
    '<script>window.ran = 1</script>\n\n<img src=x onerror="window.ran = 1">\n\n' +
      'Tom: <b onclick="window.ran = 1">close</b> 142\n\n<iframe src="https://evil.example"></iframe>\n\n' +
      '<style>body { display: none }</style>',
  );
  for (const words of ['<script>window.ran = 1</script>', '<img src=x', '<b onclick=', '<iframe src=', '<style>body']) {
    await expect(note).toContainText(words);
  }
  await expect(note.locator('script, img, b, iframe, style')).toHaveCount(0);
  expect(await page.evaluate(() => 'ran' in window)).toBe(false);
});

test('only web links can be opened, and each says which site it goes to', async ({ page }) => {
  const note = await openNote(
    page,
    [
      '[good](https://drive.example/a?b=1)',
      '[https://github.com](https://github.com@evil.example/x)',
      '[](http://evil.example:444)',
      '[script](javascript:alert(1))',
      '[mixed](JaVaScRiPt:alert(1))',
      '[entity](java&#x09;script:alert(1))',
      '[data](data:text/html,<script>alert(1)</script>)',
      '[file](file:///etc/passwd)',
      '[app](vscode://file/etc/passwd)',
      '[chat](irc://evil.example)',
      '[page](/api/captures/unstored)',
      '[other](//evil.example)',
    ].join('\n\n'),
  );
  const links = note.getByRole('link');
  await expect(links).toHaveText(['good', 'https://github.com', 'link']);
  await expect(links.nth(0)).toHaveAttribute('href', 'https://drive.example/a?b=1');
  await expect(note).toContainText('good (drive.example)');
  await expect(note).toContainText('https://github.com (evil.example)');
  await expect(note).toContainText('link (evil.example:444)');
  for (const link of await links.all()) {
    await expect(link).toHaveAttribute('target', '_blank');
    await expect(link).toHaveAttribute('rel', 'noreferrer');
  }
  await expect(note.locator('a')).toHaveCount(3);
  await expect(note).toContainText('page (/api/captures/unstored)');
});

test('hidden characters cannot show the site of a link backwards, or put another beside it', async ({ page }) => {
  const note = await openNote(page, '\u202e(moc.buhtig) [\u202a\u2066github.com\u2069\u202e](https://evil.example) (moc.buhtig)');
  const left = async (words: string) => (await note.getByText(words, { exact: true }).boundingBox())!.x;
  expect(await left('(evil.example)')).toBeGreaterThan(await left('github.com'));
  await expect(note).toContainText('(moc.buhtig) github.com (evil.example) (moc.buhtig)');
});

test('thousands of quotes inside each other do not empty the page, or lose a word', async ({ page }) => {
  const note = await openNote(page, `${'>'.repeat(5_000)}Tom`);
  await expect(note).toContainText(/>{4900,}Tom/);
  await expect(section(page, 'What CKA did').getByRole('listitem')).toHaveCount(5);
});

test('a picture in a note is never asked for', async ({ page }) => {
  const asked: string[] = [];
  page.on('request', (request) => asked.push(request.url()));
  const note = await openNote(
    page,
    '![a chart](https://evil.example/a.png)\n\n![](https://evil.example/b.png)\n\n' +
      '[![d](https://evil.example/d.png)](https://drive.example)',
  );
  await expect(note).toContainText('[Picture not loaded: a chart]');
  await expect(note).toContainText('[Picture not loaded]');
  await page.waitForLoadState('networkidle');
  expect(asked).toContain(NOTE);
  expect(asked.filter((url) => !url.startsWith('http://localhost'))).toEqual([]);
});

test('titles, details and names are shown as text', async ({ page }) => {
  const attack = '<img src=x onerror="window.ran = 1">';
  await answer(page, MEETINGS, [row({ title: attack, contentType: attack })]);
  await page.goto('/');
  await expect(section(page, 'Meetings').getByRole('link', { name: attack })).toBeVisible();
  await expect(section(page, 'Meetings')).toContainText(`· ${attack}`);
  await expect(page.locator('main img')).toHaveCount(0);

  await answer(page, NOTE, { title: attack, markdown: 'x' });
  await answer(page, HISTORY, [
    { step: 'ACTION_REJECTED', recordedAt: '2026-12-22T09:00:00Z', detail: attack, decidedBy: attack, provider: null, model: null, confidence: null, threshold: null, promptVersion: null },
  ]);
  await page.goto(MEETING);
  await expect(page.getByRole('heading', { level: 1, name: attack })).toBeVisible();
  await expect(section(page, 'What CKA did')).toContainText(`Decided by ${attack}`);
  await expect(page.locator('main img')).toHaveCount(0);
});

const GONE = 'The note cannot be opened. It was probably moved, renamed or deleted';
const noteHasGone = (page: Page) =>
  page.route(NOTE, (route) =>
    route.fulfill({ status: 404, contentType: 'application/problem+json', json: { detail: GONE } }),
  );

test('a note that goes while it is open stays on the screen, and the page says why', async ({ page }) => {
  await page.goto(MEETING);
  await expect(section(page, 'Note')).toContainText('close 142');
  await page.waitForTimeout(200); // The answer has to be in first, or there is no timer to fire.
  await noteHasGone(page);
  await page.clock.runFor(3_000);
  await expect(section(page, 'Note')).toContainText(`${GONE}. This is the last answer it gave.`);
  await expect(section(page, 'Note')).toContainText('close 142');
});

test('a note that cannot be opened says why, and the history still shows', async ({ page }) => {
  await answer(page, HISTORY, [
    { step: 'ACTION_PROPOSED', recordedAt: '2026-12-22T09:00:00Z', detail: 'x', decidedBy: null, provider: null, model: null, confidence: 0.896, threshold: 0.9, promptVersion: null },
  ]);
  await noteHasGone(page);
  await page.goto(MEETING);
  await expect(section(page, 'Note')).toContainText(GONE);
  await expect(section(page, 'What CKA did').getByRole('listitem')).toContainText('Scored 89.6%, against a line of 90%');
});

test('a back end that stops leaves the note on the screen, and says so', async ({ page }) => {
  await page.goto(MEETING);
  const note = section(page, 'Note');
  await expect(note).toContainText('close 142');
  await page.waitForTimeout(200); // The answer has to be in first, or there is no timer to fire.
  await page.route(`${BACK_END}/**`, (route) => route.abort());
  await page.clock.runFor(3_000);
  await expect(note).toContainText('Cannot connect to the back end. This is the last answer it gave.');
  await expect(note).toContainText('close 142');
});

test('a note goes from the screen when its reader is signed out', async ({ page }) => {
  await page.goto(MEETING);
  await expect(section(page, 'Note')).toContainText('close 142');
  await page.waitForTimeout(200); // The answer has to be in first, or there is no timer to fire.
  await page.route(`${BACK_END}/api/**`, (route) => route.fulfill({ status: 401, body: '' }));
  await page.clock.runFor(3_000);
  await expect(section(page, 'Note')).toContainText('Sign in to see this.');
  await expect(page.getByText('close 142')).toHaveCount(0);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Meeting');
});

test('leaving a page stops its questions', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('link', { name: 'Sprint 14 refinement' }).click();
  await expect(section(page, 'Note')).toContainText('close 142');
  await page.waitForTimeout(200);
  const asked: string[] = [];
  page.on('request', (request) => asked.push(request.url()));
  await page.clock.runFor(3_000);
  await expect.poll(() => asked).toContain(NOTE);
  expect(asked).not.toContain(MEETINGS);
});

test('nothing is wider than the screen, and a finger can hit the links', async ({ page, isMobile }) => {
  const long = 'x'.repeat(300);
  await answer(page, MEETINGS, [row({ title: long }), row({ chainId: '2' })]);
  const fits = () => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth);
  await page.goto('/');
  const link = section(page, 'Meetings').getByRole('link', { name: 'Stand-up' });
  await expect(link).toBeVisible();
  expect(await fits()).toBe(true);
  if (isMobile) expect((await link.boundingBox())?.height).toBeGreaterThanOrEqual(44);

  const back = page.getByRole('link', { name: 'All meetings' });
  await openNote(page, `# ${long}\n\n\`${long}\`\n\n    ${long}\n\n- ${long}\n\n[${long}](https://drive.example)\n\n# Transcript\n\n${long}`);
  if (isMobile) expect((await back.boundingBox())?.height).toBeGreaterThanOrEqual(44);
  await page.getByText('Transcript', { exact: true }).click();
  expect(await fits()).toBe(true);
});
