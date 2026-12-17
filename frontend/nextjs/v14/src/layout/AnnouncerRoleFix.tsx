/**
 * Client component that keeps removing role alert from Next.js's route
 * announcer while keeping aria-live, so tests find only real alerts.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useEffect } from 'react';

/** The id Next.js gives its route announcer element. */
export const ANNOUNCER_ID = '__next-route-announcer__';

/**
 * Finds Next.js's route announcer (in the page, or inside the shadow root the
 * App Router uses) and removes its `role="alert"`, keeping `aria-live`.
 * Returns true once the announcer was found.
 */
export function demoteRouteAnnouncer(doc: Document = document): boolean {
  const host = doc.querySelector('next-route-announcer');
  const announcer = doc.getElementById(ANNOUNCER_ID) ?? host?.shadowRoot?.getElementById(ANNOUNCER_ID) ?? null;
  if (!announcer) return false;
  if (announcer.hasAttribute('role')) announcer.removeAttribute('role');
  if (!announcer.getAttribute('aria-live')) announcer.setAttribute('aria-live', 'assertive');
  return true;
}

/**
 * Next.js mounts a hidden "route announcer" that reads the new page title to
 * screen readers after a client-side navigation. It is an empty element with
 * `role="alert"`, so `getByRole('alert')` finds it next to the app's real
 * error messages. The shared tests expect exactly one alert (or none), so this
 * component keeps the announcer working through `aria-live="assertive"` alone,
 * which is what actually makes screen readers speak, and drops the role.
 */
export function AnnouncerRoleFix() {
  useEffect(() => {
    demoteRouteAnnouncer();
    // The announcer is mounted after the first render (and Next.js may mount a
    // new one later, e.g. twice under Strict Mode in development), so keep
    // watching. The check is a couple of DOM lookups per batch of mutations.
    const observer = new MutationObserver(() => demoteRouteAnnouncer());
    observer.observe(document.body, { childList: true, subtree: true });
    return () => observer.disconnect();
  }, []);
  return null;
}
