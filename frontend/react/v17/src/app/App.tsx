/**
 * React Router 6 route table with nested routes under the layout and a
 * RequireAuth-wrapped dashboard, plus router future flags.
 *
 * @author Animesh Kumar Dubey
 */
import { Route, Routes } from 'react-router-dom';
import { LoginPage } from '../auth/LoginPage';
import { RequireAuth } from '../auth/RequireAuth';
import { CatalogPage } from '../catalog/CatalogPage';
import { DashboardPage } from '../dashboard/DashboardPage';
import { TodosPage } from '../todos/TodosPage';
import { WhatsNewPage } from '../whats-new/WhatsNewPage';
import { HomePage } from './HomePage';
import { Layout } from './Layout';
import { NotFoundPage } from './NotFoundPage';

/**
 * The route table, React Router 6 style: `<Routes>` picks the best match
 * (no more `<Switch>` or `exact`), each `<Route>` takes an `element` (no more
 * `component` / `render`), and nested routes render into the parent's
 * `<Outlet>`.
 *
 * No router here: main.tsx wraps this in `<BrowserRouter>`, tests in a
 * `<MemoryRouter>`.
 */
export function App() {
  return (
    <Routes>
      <Route path="/" element={<Layout />}>
        <Route index element={<HomePage />} />
        <Route path="todos" element={<TodosPage />} />
        <Route path="catalog" element={<CatalogPage />} />
        <Route path="login" element={<LoginPage />} />
        <Route
          path="dashboard"
          element={
            <RequireAuth>
              <DashboardPage />
            </RequireAuth>
          }
        />
        <Route path="whats-new" element={<WhatsNewPage />} />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}

/**
 * React Router 6.x future flags. They opt in to v7 behaviour early and
 * silence the upgrade warnings. `v7_startTransition` wraps navigations in
 * React.startTransition, which only exists from React 18, so here it is a
 * no-op.
 */
export const routerFuture = { v7_startTransition: true, v7_relativeSplatPath: true } as const;
