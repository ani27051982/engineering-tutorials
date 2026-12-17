/**
 * Dashboard page whose getServerSideProps verifies the session token, redirects
 * to login if invalid and computes order statistics.
 *
 * @author Animesh Kumar Dubey
 */
import type { GetServerSideProps } from 'next';
import Head from 'next/head';
import { clearedSessionCookie } from '@/auth/cookie';
import { LOGIN_PATH, SESSION_COOKIE } from '@/auth/constants';
import { readSessionToken } from '@/auth/session';
import { DashboardView, DashboardViewProps } from '@/dashboard/DashboardView';
import { computeStats } from '@/logic/dashboard';
import { loadOrders } from '@/server/data';

/**
 * The real guard. Middleware already bounced requests without a cookie, but
 * only this check proves the cookie was issued by this server and has not
 * expired: anyone can send a cookie named tutorial_session. Never rely on
 * middleware alone (CVE-2025-29927 let crafted requests skip middleware in
 * unpatched 11.1.4 to 15.2.2 releases; this version, 12.3.7, has the fix).
 */
export const getServerSideProps: GetServerSideProps<DashboardViewProps> = async ({ req, res }) => {
  const token = req.cookies[SESSION_COOKIE];
  const user = readSessionToken(token);
  if (!user) {
    // A forged or expired cookie: remove it so middleware stops letting it through.
    if (token) res.setHeader('Set-Cookie', clearedSessionCookie());
    return { redirect: { destination: LOGIN_PATH, permanent: false } };
  }
  const stats = computeStats(await loadOrders());
  return { props: { user, stats } };
};

/** /dashboard, rendered on the server for the signed-in user. */
export default function DashboardPage(props: DashboardViewProps) {
  return (
    <>
      <Head>
        <title>Dashboard</title>
      </Head>
      <h1>Dashboard</h1>
      <DashboardView {...props} />
    </>
  );
}
