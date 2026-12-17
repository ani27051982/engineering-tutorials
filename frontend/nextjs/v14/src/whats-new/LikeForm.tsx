/**
 * Server Component form showing the server-stored like count and posting to the
 * addLike Server Action.
 *
 * @author Animesh Kumar Dubey
 */
import { SubmitButton } from '@/auth/SubmitButton';
import { addLike } from './actions';
import { getLikes } from './likes';

/**
 * A Server Component form posting to a Server Action. The count is read on
 * the server during rendering; after the action, revalidatePath makes Next.js
 * render this again with the new number. Works with JavaScript disabled.
 */
export function LikeForm() {
  return (
    <form action={addLike} data-testid="whatsnew-demo" className="card row">
      <span>
        Likes stored on the server: <strong data-testid="like-count">{getLikes()}</strong>
      </span>
      <SubmitButton>Like this release</SubmitButton>
    </form>
  );
}
