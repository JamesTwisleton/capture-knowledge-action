'use client';

import { Fragment, type ReactNode, useState } from 'react';
import { API_URL, type Me, NotSent, request, useMe, usePerson, usePolled, useUnsentBy } from '../lib/api';

/** Starts the page again when somebody else is here, so that nothing the last person was reading stays. */
export function ForOnePerson({ children }: { children: ReactNode }) {
  const unsentBy = useUnsentBy();
  return (
    <>
      {unsentBy && (
        <p role="alert" className="problem">
          The last button {unsentBy} pressed did nothing, because they were no longer signed in.
        </p>
      )}
      <Fragment key={usePerson()}>{children}</Fragment>
    </>
  );
}

/** Who is signed in. Signing in happens on the back end's own page, which returns the browser here afterwards. */
export function SignIn() {
  usePolled<Me>('/api/me'); // Another tab or window may have signed out, or signed somebody else in.
  const me = useMe();
  const [leaving, setLeaving] = useState(false);

  const signOut = async () => {
    setLeaving(true);
    try {
      await request('/logout', {});
    } catch (e) {
      // The page has started again by now, and says so. Loading it would lose the message.
      if (e instanceof NotSent) return setLeaving(false);
    }
    // Leaves nothing that they were reading, and asks who is signed in now rather than assuming that it worked.
    window.location.reload();
  };

  if (me === undefined) return null;
  if (me === null) {
    return (
      <p className="who" data-signed-in-as="">
        <a className="tap" href={`${API_URL}/login`}>Sign in</a>
      </p>
    );
  }
  return (
    <p className="who" data-signed-in-as={me.name}>
      <span>
        {me.name} {me.role ? `(${me.role.toLowerCase()})` : 'has not been given access yet. Ask your CKA administrator.'}
      </span>
      <button className="btn" onClick={signOut} disabled={leaving}>
        {leaving ? 'Signing out…' : 'Sign out'}
      </button>
    </p>
  );
}
