/**
 * A tiny server-side store for the Server Actions demo. It lives in the
 * server process's memory: fine for a demo with one `next start` process,
 * wrong for production (several instances, restarts), where it would be a
 * database row.
 *
 * @author Animesh Kumar Dubey
 */
import 'server-only';

let likes = 0;

/** The current number of likes. */
export function getLikes(): number {
  return likes;
}

/** Adds one like and returns the new total. */
export function incrementLikes(): number {
  likes += 1;
  return likes;
}

/** Test helper: back to zero. */
export function resetLikes(): void {
  likes = 0;
}
