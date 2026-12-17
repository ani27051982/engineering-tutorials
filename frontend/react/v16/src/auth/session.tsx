/**
 * The signed-in user, shared through React Context.
 *
 * `SessionProvider` owns the state (a `useState` initialised from
 * sessionStorage, so a reload stays signed in) and `useSession()` reads it
 * anywhere below. Context is the hooks-era answer to "prop drilling".
 *
 * @author Animesh Kumar Dubey
 */
import React, { createContext, useContext, useMemo, useState, type ReactNode } from 'react';
import type { User } from '../logic/auth';

/** sessionStorage key for the signed-in user. */
export const SESSION_KEY = 'tutorial.user';

/** What `useSession()` returns. */
export interface Session {
  user: User | null;
  signIn(user: User): void;
  signOut(): void;
}

/** Reads the stored user; corrupt JSON counts as signed out. */
export function readStoredUser(storage: Storage): User | null {
  try {
    const raw = storage.getItem(SESSION_KEY);
    return raw ? (JSON.parse(raw) as User) : null;
  } catch {
    return null;
  }
}

// null default: using the hook outside the provider is a bug we want to see.
const SessionContext = createContext<Session | null>(null);

/** Props for {@link SessionProvider}. */
export interface SessionProviderProps {
  children: ReactNode;
  /** Where to persist the user (tests may pass their own Storage). */
  storage?: Storage;
}

/** Holds the session for the whole app. Wrap it around the routes. */
export function SessionProvider({ children, storage = window.sessionStorage }: SessionProviderProps) {
  // Lazy initialiser: read storage once, not on every render.
  const [user, setUser] = useState<User | null>(() => readStoredUser(storage));

  // useMemo: a new object on every render would re-render every consumer
  // even when the user did not change.
  const value = useMemo<Session>(
    () => ({
      user,
      signIn(next) {
        storage.setItem(SESSION_KEY, JSON.stringify(next));
        setUser(next);
      },
      signOut() {
        storage.removeItem(SESSION_KEY);
        setUser(null);
      },
    }),
    [user, storage],
  );
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

/** The current session. Throws if there is no `<SessionProvider>` above. */
export function useSession(): Session {
  const session = useContext(SessionContext);
  if (!session) throw new Error('useSession must be used inside <SessionProvider>');
  return session;
}
