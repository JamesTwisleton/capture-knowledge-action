import type { ReactNode } from 'react';
import { Aim } from './aim';
import { Connection } from './connection';
import './globals.css';
import { Nav } from './nav';
import { ForOnePerson, SignIn } from './sign-in';

// No title: each page has its own, which a screen reader says when somebody goes there.
export const metadata = {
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
            <ForOnePerson>{children}</ForOnePerson>
          </Aim>
        </main>
      </body>
    </html>
  );
}
