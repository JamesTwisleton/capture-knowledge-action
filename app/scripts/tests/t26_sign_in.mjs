// Drives Chrome through its DevTools protocol, for t26_sign_in.test.sh. Node's built-in WebSocket
// is the whole client, so there is no browser-automation dependency.
//
//     node t26_sign_in.mjs <DevTools port> <front end URL>     password on stdin
import { text } from 'node:stream/consumers';

const [port, frontEnd] = process.argv.slice(2);
const password = await text(process.stdin);

async function until(what, attempt, seconds = 60) {
  const deadline = Date.now() + seconds * 1000;
  for (;;) {
    const result = await attempt().catch(() => undefined);
    if (result) return result;
    if (Date.now() > deadline) throw new Error(`timed out waiting for ${what}`);
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
}

const tab = await until('Chrome to start', async () =>
  (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page'));
const socket = new WebSocket(tab.webSocketDebuggerUrl);
await new Promise((resolve) => (socket.onopen = resolve));

let lastId = 0;
const waiting = new Map();
socket.onmessage = ({ data }) => {
  const message = JSON.parse(data);
  waiting.get(message.id)?.(message.result);
};
const send = (method, params = {}) =>
  new Promise((resolve) => {
    waiting.set(++lastId, resolve);
    socket.send(JSON.stringify({ id: lastId, method, params }));
  });
const evaluate = async (expression) =>
  (await send('Runtime.evaluate', { expression, returnByValue: true })).result.value;

const signedInAs = (name) => async () =>
  (await evaluate(`document.querySelector('[data-signed-in-as]')?.dataset.signedInAs`)) === name;
const step = async (sentence, attempt) => {
  await until(sentence, attempt);
  console.log(sentence);
};

const signIn = async () => {
  await evaluate(`document.querySelector('[data-signed-in-as] a').click()`);
  await until('the sign-in page', () => evaluate(`!!document.querySelector('input[name=password]')`));
  await evaluate(`
    document.querySelector('input[name=username]').value = 'local';
    document.querySelector('input[name=password]').value = ${JSON.stringify(password)};
    document.querySelector('form').submit()`);
};

try {
  await send('Page.navigate', { url: frontEnd });
  await step('the page offers sign-in to somebody signed out', signedInAs(''));

  await signIn();
  await step('signing in returns to the page, which shows who is signed in', signedInAs('local'));

  await send('Network.clearBrowserCookies');
  await evaluate(`window.dispatchEvent(new Event('focus'))`);
  await step('coming back to the page after the session has ended says so', signedInAs(''));

  await signIn();
  await until('the second sign-in', signedInAs('local'));
  await evaluate(`document.querySelector('[data-signed-in-as] button').click()`);
  await step('signing out from the page is accepted by the backend', signedInAs(''));
  process.exit(0);
} catch (error) {
  console.log(`${error.message} — at ${await evaluate('location.href + " " + document.body.innerText.slice(0, 300)')}`);
  process.exit(1);
}
