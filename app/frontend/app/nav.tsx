'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';

// Each new page adds its line here.
const PAGES = [
  { href: '/', label: 'Status' },
  { href: '/triage', label: 'Triage' },
  { href: '/trial', label: 'Trial' },
];

export function Nav() {
  const here = usePathname();
  return (
    <nav className="tabs" aria-label="Pages">
      {PAGES.map(({ href, label }) => (
        <Link key={href} href={href} aria-current={here === href ? 'page' : undefined}>
          {label}
        </Link>
      ))}
    </nav>
  );
}
