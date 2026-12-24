import type { ReactNode } from 'react';
import { Connection } from './connection';
import './globals.css';
import { Nav } from './nav';

export const metadata = {
  title: 'Capture-Knowledge-Action',
  description: 'Turn your knowledge into action automatically',
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>
        <header className="appbar">
          <span className="wordmark">
            CKA<span className="dot">·</span>
            <span className="words">Capture · Knowledge · Action</span>
          </span>
          <Nav />
          <Connection />
        </header>
        <main>{children}</main>
      </body>
    </html>
  );
}
