const UNITS = [
  ['day', 86_400],
  ['hour', 3_600],
  ['minute', 60],
] as const;

const words = new Intl.RelativeTimeFormat('en-GB');

/** "5 minutes ago", with the exact time on hover. Recounted each time the page refreshes. */
export function Age({ at }: { at: string }) {
  const then = new Date(at);
  const seconds = (Date.now() - then.getTime()) / 1000;
  const unit = UNITS.find(([, size]) => seconds >= size);
  return (
    <time dateTime={at} title={then.toLocaleString()}>
      {unit ? words.format(-Math.floor(seconds / unit[1]), unit[0]) : 'just now'}
    </time>
  );
}
