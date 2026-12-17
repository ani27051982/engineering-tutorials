/**
 * Entry point. React 18 replaces `ReactDOM.render(<App />, el)` with
 * `createRoot(el).render(<App />)`; only the new root turns on concurrent
 * rendering, automatic batching and transitions. (The old API still works
 * in 18, with a console warning, and behaves like React 17.)
 *
 * @author Animesh Kumar Dubey
 */
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router-dom';
import { providerFuture, routerFuture, routes } from './app/routes';
import './styles.css';

const router = createBrowserRouter(routes, { future: routerFuture });

createRoot(document.getElementById('root')!).render(
  // StrictMode (development only): double-invokes render functions and,
  // new in 18, mounts → unmounts → remounts every component to flush out
  // effects that forget to clean up. Production builds are unaffected.
  <StrictMode>
    <RouterProvider router={router} future={providerFuture} />
  </StrictMode>,
);
