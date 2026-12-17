/**
 * Login route page that shows the demo account credentials and passes the
 * signIn Server Action to the login form.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { signIn } from '@/auth/actions';
import { LoginForm } from '@/auth/LoginForm';

export const metadata: Metadata = { title: 'Sign in' };

/**
 * /login. A Server Component can pass a Server Action to a Client Component
 * as a prop: what crosses the boundary is a reference, not the code.
 */
export default function LoginPage() {
  return (
    <>
      <h1>Sign in</h1>
      <p>
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      <LoginForm action={signIn} />
    </>
  );
}
