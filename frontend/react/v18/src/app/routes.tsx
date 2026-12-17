/**
 * React Router data-router route objects with a loader-guarded dashboard, plus
 * the router and provider future flags.
 *
 * @author Animesh Kumar Dubey
 */
import type { FutureConfig as ProviderFuture } from 'react-router-dom';
import type { RouteObject } from 'react-router-dom';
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
 * The route table, as plain objects (React Router 6.4+ "data router").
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

/**
 * Opt in to React Router 7 behaviour now (and silence the upgrade warnings).
 * v7_startTransition wraps navigations in React 18's startTransition.
 */
export const routerFuture = {
  v7_fetcherPersist: true,
  v7_normalizeFormMethod: true,
  v7_partialHydration: true,
  v7_relativeSplatPath: true,
  v7_skipActionErrorRevalidation: true,
} as const;

/** Future flags for `<RouterProvider future={...}>`. */
export const providerFuture: Partial<ProviderFuture> = { v7_startTransition: true };
