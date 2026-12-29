/**
 * The signed-in user, shared through React 15's *legacy context*.
 *
 * Three pieces:
 *
 * 1. `createSessionStore(storage)`: a plain object that owns the user,
 *    persists it in sessionStorage['tutorial.user'] and tells subscribers
 *    when it changes.
 * 2. `<SessionProvider store={...}>`: puts the store on legacy context with
 *    `childContextTypes` + `getChildContext()`.
 * 3. `withSession(Component)`: a higher-order component that reads the
 *    store from context (`contextTypes`), subscribes to it, and passes
 *    `user` and `session` down as ordinary props.
 *
 * Why so much ceremony? The React 15 docs call legacy context experimental
 * and discourage it: the API was expected to change (it did, in 16.3), and
 * a context *value* that changes does not reliably reach consumers,
 * because any component in between whose `shouldComponentUpdate` returns
 * false (a `PureComponent`, for example) stops the update from flowing
 * down. So the context carries something that never changes (the store)
 * and each consumer subscribes to it, the trick react-redux uses. (React
 * Router 4 does not: its location only travels down with re-renders, so a
 * `PureComponent` in between can leave a link or route stale.)
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import type { User } from '../logic/auth';

/** sessionStorage key for the signed-in user. */
export const SESSION_KEY = 'tutorial.user';

/** The session store that the provider shares. */
export interface SessionStore {
  /** The signed-in user, or null. */
  getUser(): User | null;
  signIn(user: User): void;
  signOut(): void;
  /** Calls `listener` after every change; returns a function that unsubscribes. */
  subscribe(listener: () => void): () => void;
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

/** Builds a store over `storage`, starting from whatever user it holds. */
export function createSessionStore(storage: Storage = window.sessionStorage): SessionStore {
  let user = readStoredUser(storage);
  const listeners: Array<() => void> = [];
  const notify = () => listeners.slice().forEach((listener) => listener());
  return {
    getUser: () => user,
    signIn(next) {
      storage.setItem(SESSION_KEY, JSON.stringify(next));
      user = next;
      notify();
    },
    signOut() {
      storage.removeItem(SESSION_KEY);
      user = null;
      notify();
    },
    subscribe(listener) {
      listeners.push(listener);
      return () => {
        const index = listeners.indexOf(listener);
        if (index >= 0) listeners.splice(index, 1);
      };
    },
  };
}

/** PropTypes shape of a {@link SessionStore}, for contextTypes and propTypes. */
export const sessionStoreShape = PropTypes.shape({
  getUser: PropTypes.func.isRequired,
  signIn: PropTypes.func.isRequired,
  signOut: PropTypes.func.isRequired,
  subscribe: PropTypes.func.isRequired,
});

/** What legacy context carries. */
const sessionContextTypes = { session: sessionStoreShape.isRequired };

/** Props for {@link SessionProvider}. */
export interface SessionProviderProps {
  store: SessionStore;
  children?: React.ReactNode;
}

/**
 * Makes `store` available to every `withSession` component below.
 * Renders its single child (React 15 components return one element).
 */
export class SessionProvider extends Component<SessionProviderProps, {}> {
  static propTypes = {
    store: sessionStoreShape.isRequired,
    children: PropTypes.element.isRequired,
  };

  // Legacy context, step 1: declare what this component provides...
  static childContextTypes = sessionContextTypes;

  // ...step 2: provide it. React calls this whenever the provider renders.
  getChildContext() {
    return { session: this.props.store };
  }

  render() {
    return React.Children.only(this.props.children);
  }
}

/** The props {@link withSession} adds. */
export interface SessionProps {
  /** The signed-in user, or null; re-rendered when it changes. */
  user: User | null;
  /** The store, to sign in or out. */
  session: SessionStore;
}

/**
 * Higher-order component: `withSession(DashboardPage)` returns a component
 * that reads the store from legacy context, subscribes to it in
 * `componentDidMount`, unsubscribes in `componentWillUnmount`, and renders
 * the wrapped component with `user` and `session` props.
 *
 * Before hooks (16.8) this, or a render prop, was how logic was shared.
 */
export function withSession<P>(Wrapped: React.ComponentClass<P & SessionProps>) {
  type OuterProps = Pick<P, Exclude<keyof P, keyof SessionProps>>;

  class WithSession extends Component<OuterProps, { user: User | null }> {
    // Legacy context, step 3: a consumer declares what it reads...
    static contextTypes = sessionContextTypes;
    static displayName = `withSession(${Wrapped.displayName || Wrapped.name || 'Component'})`;

    // ...and finds it on this.context. `declare`: React sets it, not us.
    declare context: { session: SessionStore };
    private unsubscribe: (() => void) | null = null;

    constructor(props: OuterProps, context: { session: SessionStore }) {
      super(props, context);
      this.state = { user: context.session.getUser() };
    }

    componentDidMount() {
      this.unsubscribe = this.context.session.subscribe(() => {
        // Updater form: React may apply setState later, batched.
        this.setState(() => ({ user: this.context.session.getUser() }));
      });
      // The user may have changed between render and subscribe.
      if (this.context.session.getUser() !== this.state.user) {
        this.setState(() => ({ user: this.context.session.getUser() }));
      }
    }

    componentWillUnmount() {
      if (this.unsubscribe) this.unsubscribe();
    }

    render() {
      const props = { ...(this.props as object), user: this.state.user, session: this.context.session };
      return <Wrapped {...(props as P & SessionProps)} />;
    }
  }
  return WithSession;
}
