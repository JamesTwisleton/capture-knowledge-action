import { type ReactNode, useEffect, useRef, useState } from 'react';
import { CANNOT_CONNECT, type Polled } from '../lib/api';

/** A titled part of a page, which handles "loading" and "failed" so that its content need not. */
export function Section<T>({
  title,
  polled: { data, problem },
  arrives,
  children,
}: {
  title: string;
  polled: Polled<T>;
  /** What a person waits for here. When there is more of it, a screen reader is told, because nothing else on the page says so. */
  arrives?: (data: T) => { id: number }[];
  children: (data: T) => ReactNode;
}) {
  const more = useArrivals(data && arrives?.(data));
  return (
    <section aria-label={title}>
      <h2>{title}</h2>
      {/* Always there: a screen reader announces only what appears in something that was. */}
      <div role={problem === CANNOT_CONNECT ? undefined : 'status'}>
        {problem && (
          <p className="problem">
            {problem}
            {data !== undefined && ' This is the last answer it gave.'}
          </p>
        )}
      </div>
      {arrives && (
        <p role="status" className="only-heard">
          {more > 0 && `${more} more under “${title}” since you opened this page.`}
        </p>
      )}
      {data !== undefined ? children(data) : !problem && <p className="muted">Loading…</p>}
    </section>
  );
}

/** How many have come since the first answer. One that goes and comes back is not another. */
function useArrivals(list?: { id: number }[]) {
  const seen = useRef<Set<number>>(undefined);
  const [more, setMore] = useState(0);
  const ids = list?.map(({ id }) => id).join();
  useEffect(() => {
    if (!list) return;
    const known = seen.current;
    seen.current = new Set([...(known ?? []), ...list.map(({ id }) => id)]);
    if (known) setMore((more) => more + seen.current!.size - known.size);
  }, [ids]);
  return more;
}
