/**
 * Server Actions for the what's-new demos: addLike increments likes and
 * revalidates the page, and shout uppercases submitted text.
 *
 * @author Animesh Kumar Dubey
 */
'use server';

import { revalidatePath } from 'next/cache';
import { incrementLikes } from './likes';

/** Where the demos live; revalidated after a like. */
const WHATS_NEW_PATH = '/whats-new';

/**
 * A Server Action with no return value: it changes server data, then
 * revalidatePath() discards the cached render of /whats-new, so the action's
 * response carries the page with the new count. No client state, no fetch.
 */
export async function addLike(): Promise<void> {
  incrementLikes();
  revalidatePath(WHATS_NEW_PATH);
}

/** What the shout form shows: the result or an error. */
export interface ShoutState {
  message: string | null;
  error: string | null;
}

/**
 * A Server Action for useFormState: it receives the previous state and the
 * form data, and whatever it returns becomes the form's new state.
 */
export async function shout(_previous: ShoutState, formData: FormData): Promise<ShoutState> {
  const text = String(formData.get('text') ?? '').trim();
  if (!text) return { message: null, error: 'Type something first' };
  return { message: `${text.toUpperCase()}!`, error: null };
}
