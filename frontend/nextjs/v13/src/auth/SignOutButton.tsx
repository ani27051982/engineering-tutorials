'use client';

import { useState } from 'react';
import { LOGIN_PATH } from './constants';
import { hardNavigate } from './navigation';

/** Asks the server to clear the httpOnly cookie (only the server can), then leaves the page. */
export function SignOutButton() {
  const [pending, setPending] = useState(false);

  async function signOut() {
    setPending(true);
    try {
      await fetch('/api/logout', { method: 'POST' });
    } finally {
      hardNavigate(LOGIN_PATH);
    }
  }

  return (
    <button type="button" onClick={signOut} disabled={pending}>
      Sign out
    </button>
  );
}
