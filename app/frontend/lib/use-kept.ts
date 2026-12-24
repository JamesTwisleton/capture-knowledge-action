import { useEffect, useState } from 'react';

/**
 * A list whose things keep their place until you leave the page, with `gone` once the back end no longer has them.
 * New ones go underneath. So what became of a thing can be said where its buttons were, and what is above it never moves it.
 */
export function useKept<T>(list: T[], id: (thing: T) => string | number) {
  const [kept, setKept] = useState(list);
  useEffect(() => {
    const has = (things: T[], thing: T) => things.find((other) => id(other) === id(thing));
    setKept((kept) => [...kept.map((thing) => has(list, thing) ?? thing), ...list.filter((thing) => !has(kept, thing))]);
  }, [list]);
  return kept.map((thing) => ({ thing, gone: !list.some((other) => id(other) === id(thing)) }));
}
