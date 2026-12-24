import type { ReactNode } from 'react';
import type { Polled } from '../lib/api';

/** A titled part of a page, which handles "loading" and "failed" so that its content need not. */
export function Section<T>({
  title,
  polled: { data, problem },
  children,
}: {
  title: string;
  polled: Polled<T>;
  children: (data: T) => ReactNode;
}) {
  return (
    <section aria-label={title}>
      <h2>{title}</h2>
      {problem && (
        <p className="problem">
          {problem.replace(/\.?$/, '.')}
          {data !== undefined && ' This is the last answer it gave.'}
        </p>
      )}
      {data !== undefined ? children(data) : !problem && <p className="muted">Loading…</p>}
    </section>
  );
}
