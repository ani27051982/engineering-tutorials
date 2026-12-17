/**
 * React Router 7 data-mode route objects nesting the pages under the layout,
 * with a loader-guarded dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import type { RouteObject } from 'react-router';
import { LoginPage } from '../auth/LoginPage';
import { requireAuth } from '../auth/requireAuth';
import { CatalogPage } from '../catalog/CatalogPage';
import { DashboardPage } from '../dashboard/DashboardPage';
import { TodosPage } from '../todos/TodosPage';
import { WhatsNewPage } from '../whats-new/WhatsNewPage';
import { HomePage } from './HomePage';
import { Layout } from './Layout';
import { NotFoundPage } from './NotFoundPage';

/**
 * The route table, as plain objects (React Router 7 "data mode", the same
 * API as 6.4+ but imported from the single `react-router` package).
 *
 * Exported separately from the router so tests can mount the same table in
 * a memory router: `createMemoryRouter(routes, { initialEntries: ['/todos'] })`.
 */
export const routes: RouteObject[] = [
  {
    path: '/',
    element: <Layout />,
    children: [
      { index: true, element: <HomePage /> },
      { path: 'todos', element: <TodosPage /> },
      { path: 'catalog', element: <CatalogPage /> },
      { path: 'login', element: <LoginPage /> },
      {
        path: 'dashboard',
        loader: requireAuth,
        element: <DashboardPage />,
        // Shown while the loader runs on a first page load at /dashboard.
        hydrateFallbackElement: <p>Checking your session…</p>,
      },
      { path: 'whats-new', element: <WhatsNewPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
];

