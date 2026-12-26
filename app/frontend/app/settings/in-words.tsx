import { inWords, type Values } from './words';

/** @param instead what the settings would be. What that changes is marked. */
export function InWords({ values, instead }: { values: Values; instead?: Values }) {
  const before = inWords(values).map(({ text }) => text);
  return (
    <dl className="in-words">
      {inWords(instead ?? values).map(({ about, text, link }) => {
        const changes = instead && !before.includes(text);
        return (
          <div key={about} className={changes ? 'changes' : undefined}>
            <dt>
              {about} {changes && <span className="badge warn">Would change</span>}
            </dt>
            <dd>
              {text}{' '}
              {link && (
                <a href={link} target="_blank" rel="noreferrer">
                  Look at it
                </a>
              )}
            </dd>
          </div>
        );
      })}
    </dl>
  );
}
