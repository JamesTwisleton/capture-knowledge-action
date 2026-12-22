'use client';

import { useCallback, useEffect, useState } from 'react';

type Me = {
  name: string;
  role: 'VIEWER' | 'APPROVER' | 'ADMINISTRATOR' | null;
  csrfToken: string;
};

// Shown once the backend answers. Signing in happens on the backend's own page, so no password
// passes through this code; the backend sends the browser back here afterwards.
export function SignIn({ apiUrl }: { apiUrl: string }) {
  // undefined until the backend has said, so that "Sign in" does not flash at somebody signed in.
  const [me, setMe] = useState<Me | null>();

  const refresh = useCallback(async () => {
    try {
      // The session is a cookie for the backend's origin; without "include" fetch leaves it out.
      const res = await fetch(`${apiUrl}/api/me`, { credentials: 'include' });
      if (res.ok) setMe(await res.json());
      else if (res.status === 401) setMe(null);
    } catch {
      // The connection indicator already reports a backend that cannot be reached.
    }
  }, [apiUrl]);

  useEffect(() => {
    refresh();
    // The session can end while the page is open, so ask again when somebody comes back to it. Not
    // on a timer: each question counts as activity, and would stop an idle session ever ending.
    window.addEventListener('focus', refresh);
    return () => window.removeEventListener('focus', refresh);
  }, [refresh]);

  const signOut = async () => {
    try {
      await fetch(`${apiUrl}/logout`, {
        method: 'POST',
        credentials: 'include',
        headers: { 'X-CSRF-TOKEN': me!.csrfToken },
      });
    } finally {
      // Ask rather than assume, so the page never says "signed out" over a live session.
      await refresh();
    }
  };

  if (me === undefined) return null;
  if (me === null) {
    return (
      <p data-signed-in-as="">
        <a href={`${apiUrl}/login`} style={{ color: '#58a6ff' }}>Sign in</a>
      </p>
    );
  }
  return (
    <p data-signed-in-as={me.name}>
      Signed in as <strong>{me.name}</strong>
      {me.role
        ? ` (${me.role.toLowerCase()}) `
        : '. You have not been given access yet: ask your CKA administrator. '}
      <button onClick={signOut}>Sign out</button>
    </p>
  );
}
