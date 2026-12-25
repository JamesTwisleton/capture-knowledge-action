import type { ReactNode } from 'react';
import { Aim } from './aim';
import { Connection } from './connection';
import './globals.css';
import { Nav } from './nav';
import { ForOnePerson, SignIn } from './sign-in';
import { TrialBanner } from './trial-banner';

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
          <SignIn />
        </header>
        <main>
          <Aim>
            <TrialBanner />
            <ForOnePerson>{children}</ForOnePerson>
          </Aim>
        </main>
      </body>
    </html>
  );
}
