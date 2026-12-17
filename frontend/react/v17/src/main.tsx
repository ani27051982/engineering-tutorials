/**
 * Entry point. React 17 still mounts with `ReactDOM.render`; `createRoot`
 * arrives in 18.
 *
 * What did change: React 17 attaches its event listeners to this root
 * container (`#root`) instead of `document`, so several React apps (even
 * different React versions) can live on one page. And thanks to the new
 * JSX transform, this file needs no `import React`.
 *
 * @author Animesh Kumar Dubey
 */
import { StrictMode } from 'react';
import ReactDOM from 'react-dom';
import { BrowserRouter } from 'react-router-dom';
import { App, routerFuture } from './app/App';
import { SessionProvider } from './auth/session';
import './styles.css';

ReactDOM.render(
  // StrictMode (development only): double-invokes render functions to
  // surface side effects in render. Effects themselves run once in 17.
  <StrictMode>
    <BrowserRouter future={routerFuture}>
      <SessionProvider>
        <App />
      </SessionProvider>
    </BrowserRouter>
  </StrictMode>,
  document.getElementById('root'),
);
