/**
 * React Router 6 route guard component that renders its children when signed in
 * or navigates to /login.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactElement } from 'react';
import { Navigate } from 'react-router-dom';
import { useSession } from './session';

/**
 * Route guard for React Router 6: wrap the protected element.
 *
 * ```tsx
 * <Route path="dashboard" element={<RequireAuth><DashboardPage /></RequireAuth>} />
 * ```
 *
 * React Router 5 did this with a `<PrivateRoute>` that called `render` and
 * returned `<Redirect>`; v6 dropped render props, so a guard is now just a
 * component that renders `<Navigate>` or its children.
 */
export function RequireAuth({ children }: { children: ReactElement }) {
  const { user } = useSession();
  // replace: the history entry for /dashboard is swapped, so Back does not
  // bounce the visitor straight into the guard again.
  if (!user) return <Navigate to="/login" replace />;
  return children;
}
