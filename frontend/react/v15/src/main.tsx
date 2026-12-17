/**
 * Entry point: `ReactDOM.render` into #root (the only way to mount in
 * React 15; there is no StrictMode, which arrived in 16.3).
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
import { createSessionStore, SessionProvider } from './auth/session';
import './styles.css';

const sessionStore = createSessionStore(window.sessionStorage);

ReactDOM.render(
  <BrowserRouter>
    <SessionProvider store={sessionStore}>
      <App />
    </SessionProvider>
  </BrowserRouter>,
  document.getElementById('root'),
);
