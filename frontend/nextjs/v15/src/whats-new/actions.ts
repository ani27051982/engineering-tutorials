'use server';

/**
 * What the shout form shows: the result or an error.
 *
 * @author Animesh Kumar Dubey
 */
export interface ShoutState {
  message: string | null;
  error: string | null;
}

/**
 * A Server Action for React 19's useActionState: it receives the previous
 * state and the form data, and whatever it returns becomes the new state.
 */
export async function shout(_previous: ShoutState, formData: FormData): Promise<ShoutState> {
  const text = String(formData.get('text') ?? '').trim();
  if (!text) return { message: null, error: 'Type something first' };
  return { message: `${text.toUpperCase()}!`, error: null };
}
