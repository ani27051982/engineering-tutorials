/**
 * Hook that reads the signed-in user from the session store with React 18's
 * useSyncExternalStore.
 *
 * @author Animesh Kumar Dubey
 */
import { useSyncExternalStore } from 'react';
import type { User } from '../logic/auth';
import { sessionStore, type SessionStore } from './sessionStore';

/**
 * Reads the signed-in user with React 18's `useSyncExternalStore`.
 *
 * Before 18, the usual pattern was `useState` + `useEffect(subscribe)`. Under
 * concurrent rendering that can "tear": two components read the store at
 * different moments of one render and show different users.
 * `useSyncExternalStore` makes React read one consistent snapshot.
 */
export function useSession(store: SessionStore = sessionStore): User | null {
  // The third argument is the server snapshot (used during SSR hydration).
  return useSyncExternalStore(store.subscribe, store.getSnapshot, () => null);
}
