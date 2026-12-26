'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { useMay } from '../lib/api';

// Each new page adds its line here, with the request it cannot do without if not everybody may make it.
const PAGES: { href: string; label: string; needs?: string }[] = [
  { href: '/', label: 'Status' },
  { href: '/triage', label: 'Triage' },
  { href: '/prompts', label: 'Prompts', needs: 'GET /api/prompts' },
  { href: '/settings', label: 'Settings', needs: 'GET /api/configuration' },
];

export function Nav() {
  const here = usePathname();
  const may = useMay();
  return (
    <nav className="tabs" aria-label="Pages">
      {PAGES.filter(({ needs }) => !needs || may(needs)).map(({ href, label }) => (
        <Link key={href} href={href} aria-current={here === href ? 'page' : undefined}>
          {label}
        </Link>
      ))}
    </nav>
  );
}
