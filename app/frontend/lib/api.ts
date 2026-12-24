'use client';

import { useCallback, useEffect, useRef, useState } from 'react';

// The browser makes these calls, not the container, so the address must be reachable from the
// host: Docker service names don't resolve outside the network.
const API_URL = process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080';

const REFRESH_MS = 3_000;
const NO_ANSWER_MS = 10_000;

export type Provider = {
  capability: string;
  state: 'UP' | 'DOWN' | 'OFF';
  detail: string;
  checkedAt: string | null;
};

export type Status = {
  /** Null when no folder is watched. */
  polling: { polls: number; captured: number; lastPolledAt: string | null } | null;
  providers: Provider[];
};

export type UnstoredCapture = { title: string; capturedAt: string };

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
  /** ACCEPTED is being carried out now. DISMISSED comes with PR 71. */
  state: 'PENDING' | 'ACCEPTED' | 'APPLIED' | 'FAILED' | 'REJECTED' | 'DISMISSED';
  error: string | null;
  /** Null when nobody has decided, or when CKA acted by itself. */
  decidedBy: string | null;
  decidedAt: string | null;
};

export type Ticket = { id: string; title: string; url: string | null };

export type Trust = { type: Action['type']; windowDays: number; accepted: number; rejected: number };

/** Asks the back end. What it throws has a message a person can read. Given a body, it is a POST. */
export async function request<T>(path: string, body?: unknown, noAnswerMs = NO_ANSWER_MS): Promise<T> {
  let response: Response;
  let text: string;
  try {
    response = await fetch(API_URL + path, {
      signal: AbortSignal.timeout(noAnswerMs),
      ...(body !== undefined && {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      }),
    });
    text = await response.text();
  } catch {
    // A stopped back end, one that hangs, and one whose CORS headers block the read all look the
    // same from here, so this claims no more than it knows.
    throw new Error('Cannot connect to the back end.');
  }
  const answer = parse(text);
  if (!response.ok) {
    throw new Error(answer?.detail || `The back end answered with an error (${response.status}).`);
  }
  // A change may be answered with nothing. A question may not: something else is at that address.
  if (body === undefined && answer === undefined) throw new Error('The back end gave an unreadable answer.');
  return answer;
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
        problem = (e as Error).message;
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
