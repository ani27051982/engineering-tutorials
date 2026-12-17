/**
 * Unit tests for TextField.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import { createRef } from 'react';
import { TextField } from '../../src/app/TextField';

describe('TextField (ref as a prop)', () => {
  it('passes the ref straight to the <input>', () => {
    const ref = createRef<HTMLInputElement>();
    render(<TextField id="f" label="Email" ref={ref} />);
    expect(ref.current).toBe(screen.getByLabelText('Email'));
  });

  it('describes the input with its error', () => {
    render(<TextField id="f" label="Email" error="Email is required" errorTestId="email-error" />);
    const input = screen.getByLabelText('Email');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription('Email is required');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Email is required');
  });
});
