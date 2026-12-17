/**
 * Demo form whose async action saves a name through useActionState, with a
 * useFormStatus save button and error display.
 *
 * @author Animesh Kumar Dubey
 */
import { useActionState } from 'react';
import { useFormStatus } from 'react-dom';

/** Pretend server: rejects blank names after a short delay. */
async function saveName(name: string, delayMs: number): Promise<string> {
  await new Promise((resolve) => setTimeout(resolve, delayMs));
  if (!name.trim()) throw new Error('Name cannot be blank');
  return name.trim();
}

function SaveButton() {
  // Reads the status of the enclosing <form>; no props needed.
  const { pending } = useFormStatus();
  return (
    <button type="submit" disabled={pending}>
      {pending ? 'Saving…' : 'Save name'}
    </button>
  );
}

type NameState = { name: string; error: string | null };

/**
 * Actions + `useActionState` + `useFormStatus`. Pass an async function to
 * `<form action>`; React runs it in a transition with the FormData, tracks
 * pending, keeps the returned state, and resets the form on success.
 */
export function ActionsDemo({ delayMs = 300 }: { delayMs?: number }) {
  const [state, formAction, isPending] = useActionState<NameState, FormData>(
    async (previous, formData) => {
      try {
        return { name: await saveName(String(formData.get('name')), delayMs), error: null };
      } catch (e) {
        return { ...previous, error: (e as Error).message };
      }
    },
    { name: 'Ada', error: null },
  );
  return (
    <form action={formAction}>
      <p>
        Saved name: <strong data-testid="actions-name">{state.name}</strong> {isPending && <em>(pending)</em>}
      </p>
      <label>
        New name <input name="name" />
      </label>{' '}
      <SaveButton />
      {state.error && <p className="field-error">{state.error}</p>}
    </form>
  );
}
