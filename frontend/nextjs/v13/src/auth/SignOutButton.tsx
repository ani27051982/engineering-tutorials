/**
 * Client button that POSTs to /api/logout to clear the session cookie and then
 * navigates to the login page.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';
import { LOGIN_PATH } from './constants';
import { hardNavigate } from './navigation';

/**
 * Asks the server to clear the httpOnly cookie (only the server can), then
 * leaves the page. If the request fails the cookie is still there, and going
 * to /login would look like a sign-out that never happened: stay and say so.
 */
export function SignOutButton() {
  const [pending, setPending] = useState(false);
  const [failed, setFailed] = useState(false);

  async function signOut() {
    setPending(true);
    setFailed(false);
    try {
      const response = await fetch('/api/logout', { method: 'POST' });
      if (response.ok) {
        hardNavigate(LOGIN_PATH);
        return;
      }
    } catch {
      // Offline or server down: reported below, like an error answer.
    }
    setFailed(true);
    setPending(false);
  }

  return (
    <>
      <button type="button" onClick={signOut} disabled={pending}>
        Sign out
      </button>
      {failed && <span role="alert"> Could not sign out. Try again.</span>}
    </>
  );
}
