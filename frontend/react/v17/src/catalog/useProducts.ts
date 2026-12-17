/**
 * Hook that loads products once in an effect with an AbortController and
 * returns a loading, error or ready state.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useState } from 'react';
import type { Product } from '../logic/catalog';
import { fetchProducts } from './productsApi';

/** The three states a request can be in; a union makes impossible states unrepresentable. */
export type ProductsState =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'ready'; products: Product[] };

/**
 * Loads the products once, with the classic effect + AbortController pattern.
 *
 * The cleanup aborts the request when the page unmounts, so a late response
 * never calls setState on a component that is gone. React 17 runs effect
 * cleanups asynchronously (after the screen updates), which is why the
 * cleanup must not read DOM refs: they may already be null.
 */
export function useProducts(load: (signal: AbortSignal) => Promise<Product[]> = fetchProducts): ProductsState {
  const [state, setState] = useState<ProductsState>({ status: 'loading' });
  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal).then(
      (products) => setState({ status: 'ready', products }),
      () => {
        // An aborted request is not a failure: the component is gone.
        if (!controller.signal.aborted) setState({ status: 'error' });
      },
    );
    return () => controller.abort();
  }, [load]);
  return state;
}
