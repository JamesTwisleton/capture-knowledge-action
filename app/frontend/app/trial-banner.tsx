'use client';

import Link from 'next/link';
import { useMe } from '../lib/api';

/** On every page while CKA changes no ticket, inside `Aim`, because it moves the buttons when it comes or goes. */
export function TrialBanner() {
  const why = useMe()?.trialMode;
  if (!why) return null;
  return (
    <p role="note" className="warning-box">
      <strong>{why}.</strong> CKA changes no ticket. Accepting a proposal from the trial only records your
      answer, and earlier ones wait until it is off. <Link href="/trial">About the trial</Link>
    </p>
  );
}
