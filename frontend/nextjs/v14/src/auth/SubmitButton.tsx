/**
 * Client submit button that uses useFormStatus to disable itself and set aria-
 * busy while its form's action runs.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import type { ReactNode } from 'react';
import { useFormStatus } from 'react-dom';

/**
 * A submit button that knows whether its form's action is running.
 * useFormStatus reads the status of the nearest parent <form>, so it must
 * live in a component rendered inside that form, not in the form's own
 * component.
 */
export function SubmitButton({ children }: { children: ReactNode }) {
  const { pending } = useFormStatus();
  return (
    <button type="submit" disabled={pending} aria-busy={pending || undefined}>
      {children}
    </button>
  );
}
