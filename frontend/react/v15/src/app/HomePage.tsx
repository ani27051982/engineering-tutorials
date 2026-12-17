/**
 * React 15 landing page class component listing each lesson with a router link
 * and a one-line summary.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { Link } from 'react-router-dom';

/** One line per lesson, linking to it. */
export const LESSONS: { to: string; title: string; summary: string }[] = [
  { to: '/todos', title: 'Todos', summary: 'A class component: this.state, setState with updater functions, controlled inputs, lists and keys.' },
  { to: '/catalog', title: 'Catalog', summary: 'Loading in componentDidMount with a mounted flag, derived filtering, a PureComponent list.' },
  { to: '/login', title: 'Sign in', summary: 'A validated form, callback refs, an async auth service, the session on legacy context.' },
  { to: '/dashboard', title: 'Dashboard', summary: 'A <PrivateRoute> with React Router 4, derived statistics, sign out.' },
  { to: '/whats-new', title: "What's new", summary: 'Live demos of React 15: cleaner DOM output, full SVG, prop-types and create-react-class.' },
];

/** The landing page. */
export class HomePage extends Component<{}, {}> {
  render() {
    return (
      <div>
        <h1>React 15 tutorial</h1>
        <p>The same five-screen app in every React version; this folder shows the React 15 way.</p>
        <ul>
          {LESSONS.map((lesson) => (
            <li key={lesson.to}>
              <Link to={lesson.to}>{lesson.title}</Link>: {lesson.summary}
            </li>
          ))}
        </ul>
      </div>
    );
  }
}
