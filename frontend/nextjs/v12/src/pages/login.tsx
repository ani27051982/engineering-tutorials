/**
 * Login page showing the demo account credentials and rendering the sign-in
 * form.
 *
 * @author Animesh Kumar Dubey
 */
import Head from 'next/head';
import { LoginForm } from '@/auth/LoginForm';

/** /login. The form posts to /api/login; see auth/README.md. */
export default function LoginPage() {
  return (
    <>
      <Head>
        <title>Sign in</title>
      </Head>
      <h1>Sign in</h1>
      <p>
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      <LoginForm />
    </>
  );
}
