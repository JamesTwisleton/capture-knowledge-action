import { useMe } from '../../lib/api';

type Draft = { contentType: string; based?: number; text: string };

/**
 * What this person is writing, so that a sign-in that ends loses none of it. It stays in this tab until it is saved or
 * given up, and nobody else who signs in is shown it.
 *
 * @param contentType empty for a prompt that is being added
 */
export function useDraft(contentType: string) {
  const name = useMe()?.name;
  const key = `cka.draft ${name} ${contentType}`;
  return {
    read: (): Draft | undefined => JSON.parse(sessionStorage.getItem(key) ?? 'null') ?? undefined,
    keep: (draft: Draft) => {
      if (name) sessionStorage.setItem(key, JSON.stringify(draft));
    },
    drop: () => sessionStorage.removeItem(key),
  };
}
