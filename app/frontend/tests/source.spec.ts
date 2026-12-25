import { readdirSync, readFileSync } from 'node:fs';
import { expect, test } from '@playwright/test';

test('no page puts raw HTML on the screen', () => {
  const files = ['app', 'components', 'lib'].flatMap((folder) =>
    readdirSync(folder, { recursive: true, encoding: 'utf8' })
      .filter((name) => /\.tsx?$/.test(name))
      .map((name) => `${folder}/${name}`),
  );
  expect(files).toContain('app/page.tsx');
  expect(files.filter((file) => /innerHTML|rehype-raw/i.test(readFileSync(file, 'utf8')))).toEqual([]);
});

test('no other website can show CKA inside its own page, over a button of its own', async ({ request }) => {
  expect((await request.get('/triage')).headers()['content-security-policy']).toBe("frame-ancestors 'none'");
});
