/**
 * Full-page navigation, in its own module so tests can replace it (jsdom
 * cannot navigate).
 *
 * Signing in and out are auth boundaries: the server sets or clears an
 * httpOnly cookie that client code cannot see. A full navigation makes the
 * browser request the next page with the new cookie, so the server renders it
 * fresh, and it discards whatever the client router prefetched while the
 * visitor was signed out: the App Router's client cache may hold a prefetched
 * /dashboard that middleware redirected to /login, and router.push() would
 * reuse it. (Next.js 14's Server Actions avoid this: setting a cookie in an
 * action invalidates that cache.)
 *
 * @author Animesh Kumar Dubey
 */
export function hardNavigate(path: string): void {
  window.location.assign(path);
}
