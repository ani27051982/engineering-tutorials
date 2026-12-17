/**
 * React 18 landing page listing each lesson with a router link and a one-line
 * summary.
 *
 * @author Animesh Kumar Dubey
 */
import { Link } from 'react-router-dom';

/** One line per lesson, linking to it. */
export const LESSONS: { to: string; title: string; summary: string }[] = [
  { to: '/todos', title: 'Todos', summary: 'useReducer with pure state functions, controlled inputs, lists and keys.' },
  { to: '/catalog', title: 'Catalog', summary: 'Data loading with effects, useTransition and useDeferredValue in search, a cart.' },
  { to: '/login', title: 'Sign in', summary: 'Forms with useId, an async auth service, a useSyncExternalStore session.' },
  { to: '/dashboard', title: 'Dashboard', summary: 'A route protected by a loader, derived statistics, sign out.' },
  { to: '/whats-new', title: "What's new", summary: 'Live demos of the React 18 headline features.' },
];

/** The landing page. */
export function HomePage() {
  return (
    <>
      <h1>React 18 tutorial</h1>
      <p>The same five-screen app in every React version; this folder shows the React 18 way.</p>
      <ul>
        {LESSONS.map((lesson) => (
          <li key={lesson.to}>
            <Link to={lesson.to}>{lesson.title}</Link>: {lesson.summary}
          </li>
        ))}
      </ul>
    </>
  );
}
