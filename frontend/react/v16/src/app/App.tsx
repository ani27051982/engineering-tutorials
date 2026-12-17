/**
 * React Router 5 route table wrapped in a path-keyed error boundary and
 * Suspense, lazy-loading the catalog, dashboard and what's-new pages.
 *
 * @author Animesh Kumar Dubey
 */
import React, { lazy, Suspense } from 'react';
import { Route, Switch, useLocation } from 'react-router-dom';
import { LoginPage } from '../auth/LoginPage';
import { PrivateRoute } from '../auth/PrivateRoute';
import { TodosPage } from '../todos/TodosPage';
import { ErrorBoundary } from './ErrorBoundary';
import { HomePage } from './HomePage';
import { Layout } from './Layout';
import { NotFoundPage } from './NotFoundPage';

// Route-level code splitting (React 16.6): each lazy page becomes its own
// JavaScript chunk, downloaded the first time the route renders. React.lazy
// wants a module with a *default* export, so the named export is mapped.
const CatalogPage = lazy(() => import('../catalog/CatalogPage').then((m) => ({ default: m.CatalogPage })));
const DashboardPage = lazy(() => import('../dashboard/DashboardPage').then((m) => ({ default: m.DashboardPage })));
const WhatsNewPage = lazy(() => import('../whats-new/WhatsNewPage').then((m) => ({ default: m.WhatsNewPage })));

/**
 * The route table, React Router 5 style: `<Switch>` renders the first
 * matching `<Route>`; `exact` stops "/" from matching every path.
 *
 * Around the routes: an error boundary (a crash in one page shows a message
 * instead of a blank screen) and `<Suspense>` (what to show while a lazy
 * page's chunk downloads). The boundary is keyed by path, so navigating
 * away from a crashed page resets it.
 *
 * No router here: main.tsx wraps this in `<BrowserRouter>`, tests in a
 * `<MemoryRouter>`.
 */
export function App() {
  const location = useLocation();
  return (
    <Layout>
      <ErrorBoundary key={location.pathname}>
        <Suspense fallback={<p>Loading page…</p>}>
          <Switch>
            <Route exact path="/">
              <HomePage />
            </Route>
            <Route path="/todos">
              <TodosPage />
            </Route>
            <Route path="/catalog">
              <CatalogPage />
            </Route>
            <Route path="/login">
              <LoginPage />
            </Route>
            <PrivateRoute path="/dashboard">
              <DashboardPage />
            </PrivateRoute>
            <Route path="/whats-new">
              <WhatsNewPage />
            </Route>
            <Route>
              <NotFoundPage />
            </Route>
          </Switch>
        </Suspense>
      </ErrorBoundary>
    </Layout>
  );
}
