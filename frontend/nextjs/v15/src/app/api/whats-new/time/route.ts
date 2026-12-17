/**
 * GET /api/whats-new/time. In Next.js 14 a GET route handler that read no
 * request data was cached at build time, so this would have returned the
 * build's timestamp forever. Since 15, GET handlers are dynamic by default:
 * this runs on every request. Opt back in with
 * `export const dynamic = 'force-static'` (or `revalidate`).
 *
 * @author Animesh Kumar Dubey
 */
export function GET(): Response {
  return Response.json({ now: new Date().toISOString() });
}
