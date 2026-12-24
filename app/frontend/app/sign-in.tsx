'use client';

import { useEffect } from 'react';
import { API_URL, request, useMe } from '../lib/api';

/** Who is signed in. Signing in happens on the back end's own page, which returns the browser here afterwards. */
export function SignIn() {
  const me = useMe();

  useEffect(() => {
    // Somebody else may have signed in from another tab. Not on a timer: the pages' own questions notice the end of a
    // session.
    const ask = () => {
      if (!document.hidden) request('/api/me').catch(() => {}); // The connection says what is wrong.
    };
    window.addEventListener('focus', ask);
    document.addEventListener('visibilitychange', ask);
    return () => {
      window.removeEventListener('focus', ask);
      document.removeEventListener('visibilitychange', ask);
    };
  }, []);

  const signOut = async () => {
    await request('/logout', {}).catch(() => {});
    // Leaves nothing that they were reading, and asks who is signed in now rather than assuming that it worked.
    window.location.reload();
  };

  if (me === undefined) return null;
  if (me === null) {
    return (
      <p className="who" data-signed-in-as="">
        <a href={`${API_URL}/login`}>Sign in</a>
      </p>
    );
  }
  return (
    <p className="who" data-signed-in-as={me.name}>
      <span>
        {me.name} {me.role ? `(${me.role.toLowerCase()})` : 'has not been given access yet. Ask your CKA administrator.'}
      </span>
      <button className="btn" onClick={signOut}>
        Sign out
      </button>
    </p>
  );
}
