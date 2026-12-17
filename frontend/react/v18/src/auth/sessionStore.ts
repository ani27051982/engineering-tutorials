/**
 * The signed-in user as an *external store*: plain JavaScript that lives
 * outside React, with the three things `useSyncExternalStore` needs:
 * `subscribe`, `getSnapshot` and a way to change the value.
 *
 * Why outside React? The router's loader (the dashboard guard) runs before
 * any component renders, and it needs the same answer the components see.
 * The user is persisted in sessionStorage under `tutorial.user`, so a reload
 * stays signed in and closing the tab signs out.
 *
 * @author Animesh Kumar Dubey
 */
import type { User } from '../logic/auth';

export const SESSION_KEY = 'tutorial.user';

type Listener = () => void;

/** The store's public API; see `createSessionStore`. */
export interface SessionStore {
  subscribe(listener: Listener): () => void;
  getSnapshot(): User | null;
  signIn(user: User): void;
  signOut(): void;
}

function parse(raw: string | null): User | null {
  if (raw === null) return null;
  try {
    return JSON.parse(raw) as User;
  } catch {
    return null; // corrupt JSON: treat as signed out rather than crash the app
  }
}

/** Creates a session store over a Storage (sessionStorage by default). */
export function createSessionStore(storage: Storage = window.sessionStorage): SessionStore {
  const listeners = new Set<Listener>();
  // getSnapshot must return the SAME object until something changes:
  // parsing the JSON on every call would hand React a new object each time
  // and useSyncExternalStore would re-render forever. So we cache the parsed
  // user and only re-parse when the stored string changes.
  let lastRaw: string | null = null;
  let current: User | null = null;

  const emit = () => listeners.forEach((listener) => listener());

  return {
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    getSnapshot() {
      const raw = storage.getItem(SESSION_KEY);
      if (raw !== lastRaw) {
        lastRaw = raw;
        current = parse(raw);
      }
      return current;
    },
    signIn(user) {
      storage.setItem(SESSION_KEY, JSON.stringify(user));
      emit();
    },
    signOut() {
      storage.removeItem(SESSION_KEY);
      emit();
    },
  };
}

/** The store the app uses. */
export const sessionStore = createSessionStore();
