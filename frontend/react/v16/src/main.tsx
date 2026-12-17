/**
 * Entry point: `ReactDOM.render` into #root (React 16 has no createRoot).
 *
 * Classic JSX runtime: JSX compiles to React.createElement, so this file,
 * like every file with JSX, imports React.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import ReactDOM from 'react-dom';
import { BrowserRouter } from 'react-router-dom';
import { App } from './app/App';
import { SessionProvider } from './auth/session';
import './styles.css';

ReactDOM.render(
  // StrictMode (16.3+, development only) warns about legacy APIs such as
  // string refs and componentWillMount, and double-invokes render functions.
  <React.StrictMode>
    <BrowserRouter>
      <SessionProvider>
        <App />
      </SessionProvider>
    </BrowserRouter>
  </React.StrictMode>,
  document.getElementById('root'),
);
