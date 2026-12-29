/**
 * Entry point. Same `createRoot` as React 18, plus a React 19 option:
 * `onUncaughtError` (and its twin `onCaughtError`, not used here) reports
 * errors once, in one place
 * (React 18 re-threw caught errors and logged them twice).
 *
 * @author Animesh Kumar Dubey
 */
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
// One import path for everything router-related. (`react-router/dom` also
// exports a RouterProvider, wired to ReactDOM.flushSync for the optional
// `flushSync` navigation flag; this app does not use that flag, and a single
// entry point keeps the tests and the app on the same module.)
import { createBrowserRouter, RouterProvider } from 'react-router';
import { routes } from './app/routes';
import './styles.css';

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!, {
  onUncaughtError(error, info) {
    // A real app would send this to an error-reporting service.
    console.error('Uncaught error', error, info.componentStack);
  },
}).render(
  <StrictMode>
    <RouterProvider router={router} />
  </StrictMode>,
);
