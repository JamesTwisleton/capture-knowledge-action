'use client';

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';

// The browser makes these calls, not the container, so the address must be reachable from the
// host: Docker service names don't resolve outside the network.
export const API_URL = process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080';

const REFRESH_MS = 3_000;
const NO_ANSWER_MS = 10_000;

export type Provider = {
  capability: string;
  state: 'UP' | 'DOWN' | 'OFF';
  detail: string;
  checkedAt: string | null;
};

export type Status = {
  /** Whether everything here is the demo's, and may be deleted. */
  demo: boolean;
  /** Null when no folder is watched. */
  polling: { polls: number; captured: number; lastPolledAt: string | null } | null;
  providers: Provider[];
};

/** Two meetings may share a title, so `sourceId` is what says which one. */
export type UnstoredCapture = { sourceId: string; title: string; capturedAt: string };

export type Meeting = {
  chainId: string;
  title: string;
  contentType: string;
  capturedAt: string;
  state: 'SUMMARISING' | 'STORED';
  actions: { pending: number; applied: number; failed: number; rejected: number };
  unmatched: number;
};

export type Note = { title: string; markdown: string };

export type Step = {
  step: string;
  recordedAt: string;
  detail: string;
  provider: string | null;
  model: string | null;
  confidence: number | null;
  threshold: number | null;
  /** Null when CKA did it by itself. */
  decidedBy: string | null;
  promptVersion: number | null;
};

/** Something CKA proposed or did to a ticket. */
export type Action = {
  id: number;
  /** Null when CKA could not record the meeting. */
  meetingTitle: string | null;
  type: 'COMMENT' | 'CLOSE';
  workItemId: string;
  excerpt: string;
  confidence: number;
  threshold: number;
  provider: string;
  model: string;
  createdAt: string;
  /** ACCEPTED is being carried out now. DISMISSED failed, and somebody gave it up. */
  state: 'PENDING' | 'ACCEPTED' | 'APPLIED' | 'FAILED' | 'REJECTED' | 'DISMISSED';
  error: string | null;
  /** Null when nobody has decided, or when CKA acted by itself. */
  decidedBy: string | null;
  decidedAt: string | null;
};

/** A step CKA could not finish for a whole meeting. */
export type FailedStep = {
  id: number;
  /** Null for an event CKA cannot read, which can only be dismissed. */
  chainId: string | null;
  meetingTitle: string | null;
  step: string;
  error: string;
  failedAt: string;
  state: 'FAILED' | 'RETRYING' | 'DONE' | 'DISMISSED';
  /** The other provider that could do it, or null and then why not. */
  switchTo: string | null;
  whyNotSwitch: string | null;
};

/** Talk that may be about a ticket CKA could not name. */
export type Mention = {
  id: number;
  meetingTitle: string | null;
  excerpt: string;
  confidence: number;
  foundAt: string;
  state: 'OPEN' | 'LINKED' | 'DISMISSED';
  workItemId: string | null;
  decidedBy: string | null;
};

/** Where people's decisions say that a line should sit. */
export type Suggestion = {
  kind: 'LOWER_THRESHOLD' | 'RAISE_FLOOR' | 'CHANGE_MODEL';
  from: number | null;
  to: number | null;
  supporting: number;
  decisions: number;
  windowDays: number;
  /** How weak the evidence is. Always shown. */
  caution: string;
};

/** One version of what the model is told for one type of meeting. */
export type Prompt = { contentType: string; version: number; instructions: string };

export type Ticket = { id: string; title: string; url: string | null };

export type Trust = { type: Action['type']; windowDays: number; accepted: number; rejected: number };

/** Who is signed in. */
export type Me = {
  name: string;
  /** Null for somebody whom no administrator has given access. */
  role: 'VIEWER' | 'APPROVER' | 'ADMINISTRATOR' | null;
  /** Each request that the back end will not refuse them, such as "POST /api/actions/{id}/retry". */
  may: string[];
  csrfToken: string;
  /** Until the back end signs them out, if they do nothing more. */
  secondsLeft: number;
  endsBecause: Limit;
};

/** Nobody touched the page for 30 minutes, or it is 12 hours since they signed in. */
export type Limit = 'IDLE' | 'LONGEST';

// Undefined until the back end has said, and null when nobody is signed in.
let me: Me | null | undefined;
/** Goes up when somebody else is here, or the same person with other rights. */
let person = 0;
/** Whose last change was not sent, because by then somebody else was signed in, or nobody. */
let unsentBy: string | undefined;
/** Why nobody is signed in now, when somebody was. */
let ended: Limit | 'UNKNOWN' | undefined;
const watchers = new Set<() => void>();

/** When the person last touched the page, or 0 once the back end has been told. */
let touchedAt = 0;
/** A touch from before the page was hidden, or lost its connection, does not count when it comes back. */
const TOUCH_COUNTS_MS = 60_000;
if (typeof window !== 'undefined') {
  for (const touch of ['pointerdown', 'click', 'keydown', 'wheel']) {
    window.addEventListener(touch, () => (touchedAt = Date.now()), { capture: true, passive: true });
  }
  // A hidden page asks nothing, so a touch just before would count for nothing.
  document.addEventListener('visibilitychange', () => {
    if (document.hidden && touchedAt) request('/api/me').catch(() => {});
  });
}

function learn(now: Me | null, because?: Limit) {
  if (now) ended = undefined;
  else ended = because ?? (me ? 'UNKNOWN' : ended);
  if (me !== undefined && (now?.name !== me?.name || now?.role !== me?.role)) person++;
  me = now;
  watchers.forEach((changed) => changed());
}

function watch(changed: () => void) {
  watchers.add(changed);
  return () => watchers.delete(changed);
}

export const useMe = () =>
  useSyncExternalStore(
    watch,
    () => me,
    () => undefined,
  );

export const usePerson = () =>
  useSyncExternalStore(
    watch,
    () => person,
    () => 0,
  );

export const useUnsentBy = () =>
  useSyncExternalStore(
    watch,
    () => unsentBy,
    () => undefined,
  );

export const useEnded = () =>
  useSyncExternalStore(
    watch,
    () => ended,
    () => undefined,
  );

/** Whether the back end would let them, for whether to offer it. The list of who may do what is the back end's. */
export function useMay() {
  const me = useMe();
  return (request: string) => !!me?.may.includes(request);
}

/** Refused because of who is asking, so nothing was done. */
export class NoAccess extends Error {}

/** Somebody else is signed in now, or nobody, so the change was not sent. */
export class NotSent extends NoAccess {}

/** Asks the back end. What it throws has a message a person can read. Given a body, it is a change. */
export async function request<T>(path: string, body?: unknown, noAnswerMs = NO_ANSWER_MS, method = 'POST'): Promise<T> {
  const csrf = body !== undefined && (await tokenForAChange());
  const touch = touchedAt;
  touchedAt = 0;
  let response: Response;
  let text: string;
  try {
    response = await fetch(API_URL + path, {
      signal: AbortSignal.timeout(noAnswerMs),
      // The session is a cookie for the back end's address, which fetch leaves out unless told.
      credentials: 'include',
      headers: {
        ...(Math.abs(Date.now() - touch) < TOUCH_COUNTS_MS && { 'X-Person-Active': 'true' }),
        ...(csrf && { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf }),
      },
      ...(csrf && { method, body: JSON.stringify(body) }),
    });
    text = await response.text();
  } catch {
    touchedAt ||= touch;
    // A stopped back end, one that hangs, and one whose CORS headers block the read all look the
    // same from here, so this claims no more than it knows.
    throw new Error('Cannot connect to the back end.');
  }
  const answer = parse(text);
  if (response.status === 401) {
    learn(null, answer?.endedBecause);
    throw new NoAccess('Sign in to see this.');
  }
  if (path === '/api/me' && response.ok) learn(answer);
  // Known before anything is shown, so that no button appears, or goes, a moment after its text.
  else if (path !== '/api/me' && path.startsWith('/api/') && !me) await request('/api/me');
  if (response.status === 403) throw new NoAccess('Your access does not allow this. Ask your CKA administrator.');
  if (!response.ok) {
    throw new Error(answer?.detail || `The back end answered with an error (${response.status}).`);
  }
  // A change may be answered with nothing. A question may not: something else is at that address.
  if (body === undefined && answer === undefined) throw new Error('The back end gave an unreadable answer.');
  return answer;
}

/**
 * A change needs the session's token. The session may have ended, or be somebody else's since they signed in from
 * another tab, and then the change would carry their name. So this asks each time, and compares.
 */
async function tokenForAChange() {
  const presser = me?.name;
  const now = await request<Me>('/api/me').catch((e) => {
    if (me?.name === presser) throw e;
  });
  unsentBy = now?.name === presser ? undefined : presser;
  watchers.forEach((changed) => changed());
  if (!now || unsentBy) throw new NotSent('Not sent, because somebody else is signed in now, or nobody.');
  return now.csrfToken;
}

// Not every answer is JSON: an accepted retry is empty, and so is a refused one.
function parse(text: string) {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

export type Polled<T> = {
  /** The last good answer, kept when a later request fails. */
  data?: T;
  /** Why the latest request failed. */
  problem?: string;
  /** Asks now, for after a change. */
  refresh: () => void;
};

/** Asks for `path` every 3 seconds while the page is visible. */
export function usePolled<T>(path: string): Polled<T> {
  const [answer, setAnswer] = useState<{ data?: T; problem?: string }>({});
  const ask = useRef(() => {});

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    let latest = 0;

    ask.current = async () => {
      clearTimeout(timer);
      const mine = ++latest;
      let data: T | undefined;
      let problem: string | undefined;
      try {
        data = await request<T>(path);
      } catch (e) {
        problem = (e as Error).message.replace(/\.?$/, '.'); // Another sentence may follow it.
      }
      // Somebody asked again meanwhile, or the page has gone: this answer is out of date.
      if (mine !== latest) return;
      setAnswer((last) => (problem ? { data: last.data, problem } : { data }));
      if (!document.hidden) timer = setTimeout(ask.current, REFRESH_MS);
    };

    const visibilityChanged = () => {
      if (document.hidden) return clearTimeout(timer);
      setAnswer((last) => ({ ...last })); // Counts the ages again, before a slow answer arrives.
      ask.current();
    };

    ask.current();
    document.addEventListener('visibilitychange', visibilityChanged);
    return () => {
      latest = -1;
      setAnswer({}); // Another path's answer must not appear under this one's heading.
      ask.current = () => {}; // A change answered after the page has gone must not start it again.
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', visibilityChanged);
    };
  }, [path]);

  return { ...answer, refresh: useCallback(() => ask.current(), []) };
}
