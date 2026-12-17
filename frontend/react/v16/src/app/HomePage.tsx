/**
 * React 16 landing page listing each lesson with a router link and a one-line
 * summary.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { Link } from 'react-router-dom';

/** One line per lesson, linking to it. */
export const LESSONS: { to: string; title: string; summary: string }[] = [
  { to: '/todos', title: 'Todos', summary: 'Hooks: useReducer with pure state functions, controlled inputs, lists and keys.' },
  { to: '/catalog', title: 'Catalog', summary: 'Data loading with a custom hook, derived filtering with useMemo, a cart toast in a portal.' },
  { to: '/login', title: 'Sign in', summary: 'A validated form, an async auth service, the session in Context.' },
  { to: '/dashboard', title: 'Dashboard', summary: 'A <PrivateRoute>, derived statistics, sign out, lazy-loaded with React.lazy.' },
  { to: '/whats-new', title: "What's new", summary: 'Live demos of what React 16 added: fragments, error boundaries, portals, refs, context, lazy, memo, hooks.' },
];

/** The landing page. */
export function HomePage() {
  return (
    <>
      <h1>React 16 tutorial</h1>
      <p>The same five-screen app in every React version; this folder shows the React 16 way.</p>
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
