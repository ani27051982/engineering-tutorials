/**
 * Labelled input with an optional error message that receives ref as an
 * ordinary prop, React 19 style.
 *
 * @author Animesh Kumar Dubey
 */
import type { ComponentProps, Ref } from 'react';

/** Props for {@link TextField}: a label, an optional error, and any <input> prop. */
export interface TextFieldProps extends Omit<ComponentProps<'input'>, 'ref' | 'id'> {
  id: string;
  label: string;
  error?: string | null;
  /** React 19: `ref` is an ordinary prop for function components. */
  ref?: Ref<HTMLInputElement>;
  /** data-testid for the error message. */
  errorTestId?: string;
}

/**
 * A labelled input with an error message underneath.
 *
 * React 19 idiom: `ref` arrives in props like any other prop, so the
 * component just passes it on. In React 16-18 this needed
 * `forwardRef((props, ref) => ...)`, which still works in 19
 * but is due to be deprecated.
 */
export function TextField({ id, label, error, ref, errorTestId, ...input }: TextFieldProps) {
  const errorId = `${id}-error`;
  return (
    <>
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        ref={ref}
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? errorId : undefined}
        {...input}
      />
      {error && (
        <p id={errorId} className="field-error" data-testid={errorTestId}>
          {error}
        </p>
      )}
    </>
  );
}
