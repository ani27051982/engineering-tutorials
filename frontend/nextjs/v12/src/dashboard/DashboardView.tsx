/**
 * Dashboard body that welcomes the user and shows server-computed stat cards,
 * the category revenue table and a sign-out button.
 *
 * @author Animesh Kumar Dubey
 */
import type { User } from '@/logic/auth';
import type { DashboardStats } from '@/logic/dashboard';
import { SignOutButton } from '@/auth/SignOutButton';
import { CategoryTable } from './CategoryTable';
import { StatCards } from './StatCards';

/** Props computed on the server by the dashboard's getServerSideProps. */
export interface DashboardViewProps {
  user: User;
  stats: DashboardStats;
}

/**
 * The dashboard body. It receives finished numbers: computeStats ran on the
 * server, so the raw orders never travel to the browser.
 */
export function DashboardView({ user, stats }: DashboardViewProps) {
  return (
    <>
      <p data-testid="welcome">Welcome, {user.name}</p>
      <StatCards stats={stats} />
      <CategoryTable rows={stats.revenueByCategory} />
      <p>
        <SignOutButton />
      </p>
    </>
  );
}
