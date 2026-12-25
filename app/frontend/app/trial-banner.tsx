'use client';

import Link from 'next/link';
import { useMe } from '../lib/api';

/** On every page while CKA changes no ticket, inside `Aim`, because it moves the buttons when it comes or goes. */
export function TrialBanner() {
  if (!useMe()?.trialMode) return null;
  return (
    <p role="note" className="warning-box">
      <strong>Trial mode is on.</strong> CKA changes no ticket. Accepting a proposal from the trial records your answer, and
      nothing else. <Link href="/trial">About the trial</Link>
    </p>
  );
}
