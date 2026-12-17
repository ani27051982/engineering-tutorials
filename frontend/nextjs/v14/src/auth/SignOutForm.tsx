/**
 * Server Component form whose action is the signOut Server Action, submitted
 * with a pending-aware button.
 *
 * @author Animesh Kumar Dubey
 */
import { signOut } from './actions';
import { SubmitButton } from './SubmitButton';

/**
 * A Server Component with a form whose action is a Server Action: no client
 * code is needed to sign out (the pending state comes from SubmitButton).
 */
export function SignOutForm() {
  return (
    <form action={signOut}>
      <SubmitButton>Sign out</SubmitButton>
    </form>
  );
}
