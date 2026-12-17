/**
 * React 19 landing page that sets the document title and lists each lesson with
 * a router link and summary.
 *
 * @author Animesh Kumar Dubey
 */
import { Link } from 'react-router';

/** One line per lesson, linking to it. */
export const LESSONS: { to: string; title: string; summary: string }[] = [
  { to: '/todos', title: 'Todos', summary: 'An async Action in startTransition, useOptimistic while saving, useReducer for the list.' },
  { to: '/catalog', title: 'Catalog', summary: 'use(promise) under Suspense and an error boundary, deferred search, a cart.' },
  { to: '/login', title: 'Sign in', summary: '<form action>, useActionState, useFormStatus, ref as a prop.' },
  { to: '/dashboard', title: 'Dashboard', summary: 'A loader-guarded route reading its data with use(), sign out.' },
  { to: '/whats-new', title: "What's new", summary: 'Live demos of the React 19 features.' },
];

/** The landing page. */
export function HomePage() {
  return (
    <>
      <title>React 19 tutorial</title>
      <h1>React 19 tutorial</h1>
      <p>The same five-screen app in every React version; this folder shows the React 19 way.</p>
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
