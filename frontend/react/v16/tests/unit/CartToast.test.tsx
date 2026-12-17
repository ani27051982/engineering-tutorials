/**
 * Unit tests for CartToast.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen } from '@testing-library/react';
import React from 'react';
import { CartToast } from '../../src/catalog/CartToast';

describe('CartToast (portal)', () => {
  it('renders into document.body, outside the component container', () => {
    const { container } = render(<CartToast message="Added Kite to the cart" onDone={() => {}} />);
    const toast = screen.getByRole('status');
    expect(toast).toHaveTextContent('Added Kite to the cart');
    expect(container).not.toContainElement(toast);
    expect(toast.parentElement).toBe(document.body);
  });

  it('renders nothing without a message', () => {
    render(<CartToast message={null} onDone={() => {}} />);
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('calls onDone after the duration', () => {
    vi.useFakeTimers();
    const onDone = vi.fn();
    render(<CartToast message="hi" onDone={onDone} durationMs={1000} />);
    act(() => {
      vi.advanceTimersByTime(999);
    });
    expect(onDone).not.toHaveBeenCalled();
    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(onDone).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });
});
