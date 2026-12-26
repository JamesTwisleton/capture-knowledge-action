'use client';

import { type KeyboardEvent, type MouseEvent, type ReactNode, useEffect, useRef } from 'react';

/** Longer than it takes to press what you have already aimed at. */
const JUST_NOW_MS = 500;
/** How late a press may be handed over. */
const LATEST_MS = 10_000;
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
      if (!same(now, next)) {
        const layout: Layout = { until: Infinity, scroll, buttons: now };
        // Counted from when the move can be seen, which on a slow phone is well after it was made.
        requestAnimationFrame(() => setTimeout(() => (layout.until = performance.now() + JUST_NOW_MS)));
        before.current = [...recent(before.current, performance.now() - LATEST_MS), layout];
      }
      now = next;
    });
    changes.observe(page.current!, { childList: true, subtree: true, characterData: true });
    window.addEventListener('scroll', scrolled, { passive: true });
    return () => {
      changes.disconnect();
      window.removeEventListener('scroll', scrolled);
    };
  }, []);

  const check = (event: MouseEvent) => {
    const pressed = (event.target as Element).closest(BUTTONS);
    if (!pressed || !event.detail) return; // The keyboard sends no detail, and presses what it is on.
    // When it was pressed, and not now: a busy phone hands a press over late.
    const another = recent(before.current, event.timeStamp).some(({ scroll, buttons }) => {
      // Many browsers scroll when something appears above, and then the same button is still under the finger.
      const was = buttons.get(pressed);
      if (was && holds(was, event.clientX, event.clientY + scroll)) return false;
      return [...buttons].some(([button, place]) => button !== pressed && holds(place, event.pageX, event.pageY));
    });
    if (another) event.stopPropagation();
  };

  // A button that keeps its place would be pressed again and again while Enter is held.
  const once = (event: KeyboardEvent) => {
    if (event.repeat && event.key === 'Enter' && (event.target as Element).closest('button')) event.preventDefault();
  };

  return (
    <div ref={page} onClickCapture={check} onKeyDownCapture={once}>
      {children}
    </div>
  );
}

type Place = { left: number; right: number; top: number; bottom: number };
type Layout = { until: number; scroll: number; buttons: Map<Element, Place> };

const holds = ({ left, right, top, bottom }: Place, x: number, y: number) => x >= left && x <= right && y >= top && y <= bottom;

const recent = (layouts: Layout[], at: number) => layouts.filter(({ until }) => until > at);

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
