/**
 * Login route page that sets the title metadata, shows the demo account
 * credentials and renders the sign-in form.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { LoginForm } from '@/auth/LoginForm';

export const metadata: Metadata = { title: 'Sign in' };

/** /login. The form posts to the /api/login route handler; see auth/README.md. */
export default function LoginPage() {
  return (
    <>
      <h1>Sign in</h1>
      <p>
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      <LoginForm />
    </>
  );
}
