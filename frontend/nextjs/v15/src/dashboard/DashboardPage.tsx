/**
 * Async Server Component that awaits the signed-in user, redirects to login
 * otherwise and renders order statistics with a sign-out form.
 *
 * @author Animesh Kumar Dubey
 */
import { redirect } from 'next/navigation';
import { currentUser } from '@/auth/current-user';
import { LOGIN_PATH } from '@/auth/constants';
import { SignOutForm } from '@/auth/SignOutForm';
import { computeStats } from '@/logic/dashboard';
import { loadOrders } from '@/server/data';
import { CategoryTable } from './CategoryTable';
import { StatCards } from './StatCards';

/**
 * The real guard and the data, in one async Server Component. Middleware has
 * already bounced requests without a cookie, but only this check proves the
 * cookie was issued by this server and has not expired (currentUser awaits
 * the async cookies() of Next.js 15). `redirect()` throws a
 * special error that Next.js turns into a redirect, so nothing below it runs.
 * computeStats runs here on the server; only the numbers reach the browser.
 */
export async function DashboardPage() {
  const user = await currentUser();
  if (!user) redirect(LOGIN_PATH);
  const stats = computeStats(await loadOrders());
  return (
    <>
      <h1>Dashboard</h1>
      <p data-testid="welcome">Welcome, {user.name}</p>
      <StatCards stats={stats} />
      <CategoryTable rows={stats.revenueByCategory} />
      <SignOutForm />
    </>
  );
}
