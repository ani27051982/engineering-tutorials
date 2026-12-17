/**
 * React 17 landing page listing each lesson with a router link and a one-line
 * summary.
 *
 * @author Animesh Kumar Dubey
 */
import { Link } from 'react-router-dom';

/** One line per lesson, linking to it. */
export const LESSONS: { to: string; title: string; summary: string }[] = [
  { to: '/todos', title: 'Todos', summary: 'useReducer with pure state functions, controlled inputs, lists and keys.' },
  { to: '/catalog', title: 'Catalog', summary: 'Data loading with a custom hook, derived filtering with useMemo, a cart.' },
  { to: '/login', title: 'Sign in', summary: 'A validated form, an async auth service, the session in Context.' },
  { to: '/dashboard', title: 'Dashboard', summary: 'A route protected by <RequireAuth>, derived statistics, sign out.' },
  { to: '/whats-new', title: "What's new", summary: 'Live demos of what React 17 changed: JSX transform, events, effects.' },
];

/** The landing page. */
export function HomePage() {
  return (
    <>
      <h1>React 17 tutorial</h1>
      <p>The same five-screen app in every React version; this folder shows the React 17 way.</p>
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
