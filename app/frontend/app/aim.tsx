'use client';

import { type MouseEvent, type ReactNode, useEffect, useRef } from 'react';

/** Longer than it takes to press what you have already aimed at. */
const JUST_NOW_MS = 500;
/** All but one that lies over the page, which looks after what is under it itself. */
const BUTTONS = 'button:not(.over-the-page *)';

/**
 * Ignores a press where another button was a moment ago. Lists grow by themselves, which moves what is under them,
 * and a finger on its way to "Dismiss" must not accept something instead.
 */
export function Aim({ children }: { children: ReactNode }) {
  const page = useRef<HTMLDivElement>(null);
  const before = useRef<Layout[]>([]);

  useEffect(() => {
    let now = buttonsOf(page.current!);
    let scroll = window.scrollY; // From the last event, because by the time a change is noticed the browser has scrolled.
    const scrolled = () => (scroll = window.scrollY);
    const changes = new MutationObserver(() => {
      const next = buttonsOf(page.current!);
      if (!same(now, next)) before.current = [...recent(before.current), { until: performance.now() + JUST_NOW_MS, scroll, buttons: now }];
      now = next;
    });
    changes.observe(page.current!, { childList: true, subtree: true, characterData: true, attributes: true });
    window.addEventListener('scroll', scrolled, { passive: true });
    return () => {
      changes.disconnect();
      window.removeEventListener('scroll', scrolled);
    };
  }, []);

  const check = (event: MouseEvent) => {
    const pressed = (event.target as Element).closest(BUTTONS);
    if (!pressed || !event.detail) return; // The keyboard sends no detail, and presses what it is on.
    const another = recent(before.current).some(({ scroll, buttons }) => {
      // Many browsers scroll when something appears above, and then the same button is still under the finger.
      const was = buttons.get(pressed);
      if (was && holds(was, event.clientX, event.clientY + scroll)) return false;
      return [...buttons].some(([button, place]) => button !== pressed && holds(place, event.pageX, event.pageY));
    });
    if (another) event.stopPropagation();
  };

  return (
    <div ref={page} onClickCapture={check}>
      {children}
    </div>
  );
}

type Place = { left: number; right: number; top: number; bottom: number };
type Layout = { until: number; scroll: number; buttons: Map<Element, Place> };

const holds = ({ left, right, top, bottom }: Place, x: number, y: number) => x >= left && x <= right && y >= top && y <= bottom;

const recent = (layouts: Layout[]) => layouts.filter(({ until }) => until > performance.now());

/** Where each button is on the page. */
function buttonsOf(page: Element) {
  return new Map(
    [...page.querySelectorAll(BUTTONS)].map((button): [Element, Place] => {
      const { left, right, top, bottom } = button.getBoundingClientRect(); // The page never scrolls sideways.
      return [button, { left, right, top: top + window.scrollY, bottom: bottom + window.scrollY }];
    }),
  );
}

const same = (a: Map<Element, Place>, b: Map<Element, Place>) =>
  a.size === b.size && [...a].every(([button, { top, left }]) => b.get(button)?.top === top && b.get(button)?.left === left);
