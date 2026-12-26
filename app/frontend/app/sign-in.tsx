'use client';

import { useRouter } from 'next/navigation';
import { Fragment, type ReactNode, useEffect, useRef, useState } from 'react';
import { API_URL, type Me, NotSent, request, useEnded, useMe, usePerson, usePolled, useUnsentBy } from '../lib/api';

const WARN_SECONDS = 5 * 60;
const COME_BACK_TO = 'cka.comeBackTo';

const WHY_ENDED = {
  IDLE: 'You were signed out because nobody used this page for 30 minutes.',
  LONGEST: 'You were signed out because a sign-in lasts 12 hours at most.',
  UNKNOWN: 'You are no longer signed in. Somebody may have signed out in another window, or CKA may have restarted.',
};

/** Signing in ends on the first page, whichever this is, so this remembers where to go from there. */
function SignInLink({ children, className }: { children: ReactNode; className?: string }) {
  const remember = () => sessionStorage.setItem(COME_BACK_TO, location.pathname + location.search);
  return (
    <a className={className} href={`${API_URL}/login`} onClick={remember}>
      {children}
    </a>
  );
}

function useComeBack() {
  const router = useRouter();
  useEffect(() => {
    const page = sessionStorage.getItem(COME_BACK_TO);
    sessionStorage.removeItem(COME_BACK_TO);
    // Anywhere but the first page, they came another way.
    if (page && location.pathname === '/') router.replace(page);
  }, [router]);
}

/** Starts the page again when somebody else is here, so that nothing the last person was reading stays. */
export function ForOnePerson({ children }: { children: ReactNode }) {
  const unsentBy = useUnsentBy();
  const ended = useEnded();
  return (
    <>
      {ended && (
        <p role="alert" className="problem">
          {WHY_ENDED[ended]} Sign in to come back to this page.
        </p>
      )}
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
  useComeBack();
  const { refresh } = usePolled<Me>('/api/me'); // Another tab or window may have signed out, or signed somebody else in.
  const me = useMe();
  const [leaving, setLeaving] = useState(false);
  const says = useRef<HTMLSpanElement>(null);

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
        <SignInLink>Sign in</SignInLink>
      </p>
    );
  }
  // In the place of their name, so that it neither covers a button nor pushes one down.
  const ending = me.secondsLeft <= WARN_SECONDS;
  const minutes = Math.max(1, Math.ceil(me.secondsLeft / 60));
  return (
    <p className="who" data-signed-in-as={me.name}>
      <span ref={says} tabIndex={-1} role={ending ? 'alert' : undefined} className={ending ? 'ending' : undefined}>
        {ending
          ? `Signing out in ${minutes} min.`
          : `${me.name} ${me.role ? `(${me.role.toLowerCase()})` : 'has not been given access yet. Ask your CKA administrator.'}`}
      </span>
      {ending && me.endsBecause === 'IDLE' && (
        <button
          className="btn"
          onClick={() => {
            says.current?.focus(); // The button is about to go, and in Safari the keyboard's place with it.
            refresh();
          }}
        >
          Stay signed in
        </button>
      )}
      {ending && me.endsBecause === 'LONGEST' && <SignInLink className="btn">Sign in again</SignInLink>}
      <button className="btn" onClick={signOut} disabled={leaving}>
        {leaving ? 'Signing out…' : 'Sign out'}
      </button>
    </p>
  );
}
