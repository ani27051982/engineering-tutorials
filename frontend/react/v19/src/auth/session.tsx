/**
 * Session plumbing for components: which store to read, and a hook to read
 * it. The store itself (sessionStore.ts) is plain JavaScript, so the router
 * loader can use it too.
 *
 * @author Animesh Kumar Dubey
 */
import { createContext, use, useSyncExternalStore } from 'react';
import type { User } from '../logic/auth';
import { sessionStore, type SessionStore } from './sessionStore';

/**
 * Which session store the tree uses. The default is the app's store; tests
 * (or Storybook) wrap a subtree to use another:
 *
 * ```tsx
 * <SessionStoreContext value={fakeStore}>...</SessionStoreContext>
 * ```
 *
 * React 19: a context object *is* a provider. `<SessionStoreContext.Provider>`
 * still works but is on its way out.
 */
export const SessionStoreContext = createContext<SessionStore>(sessionStore);

/** The store from context. `use(Context)` works like useContext, and may sit inside an `if`. */
export function useSessionStore(): SessionStore {
  return use(SessionStoreContext);
}

/** The signed-in user (or null), kept in sync with useSyncExternalStore. */
export function useSession(): User | null {
  const store = useSessionStore();
  return useSyncExternalStore(store.subscribe, store.getSnapshot, () => null);
}
