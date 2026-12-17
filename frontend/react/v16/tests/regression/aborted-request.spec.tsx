/**
 * Named regression: "state update after the page was left".
 *
 * Leaving /catalog while /api/products.json is still in flight used to let
 * the late response (or its AbortError) reach setState on an unmounted
 * component: in React 17 that logs "Can't perform a React state update on an
 * unmounted component", and an AbortError would flash "Could not load
 * products" if the component were reused. The hook's cleanup must abort the
 * request and ignore the rejection.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { render } from '@testing-library/react';
import { CatalogPage } from '../../src/catalog/CatalogPage';

describe('regression: leaving the catalog mid-request', () => {
  it('aborts the request and never touches state afterwards', async () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    let signal!: AbortSignal;
    let reject!: (reason: unknown) => void;
    const load = (s: AbortSignal) => {
      signal = s;
      return new Promise<never>((_, r) => (reject = r));
    };
    const { unmount } = render(<CatalogPage loadProducts={load} />);
    unmount();
    expect(signal.aborted).toBe(true);
    reject(new DOMException('The operation was aborted.', 'AbortError'));
    await new Promise((r) => setTimeout(r, 0));
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
