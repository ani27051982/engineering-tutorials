/**
 * Helper that wraps a one-shot request observable in a loading, error and data
 * state, with an initial loading value for toSignal.
 *
 * @author Animesh Kumar Dubey
 */
import { Observable, catchError, map, of, startWith } from 'rxjs';

/** What a template needs to show a request: still loading, failed, or the data. */
export interface LoadState<T> {
  loading: boolean;
  error: boolean;
  data: T | null;
}

/** The state before the first response arrives (also toSignal's initial value). */
export function loadingState<T>(): LoadState<T> {
  return { loading: true, error: false, data: null };
}

/**
 * Wraps a one-shot request so a template can render all three states.
 * catchError turns a failed request into the error state; without it toSignal()
 * would throw the error at every template that reads the signal.
 */
export function toLoadState<T>(source: Observable<T>): Observable<LoadState<T>> {
  return source.pipe(
    map((data): LoadState<T> => ({ loading: false, error: false, data })),
    catchError(() => of<LoadState<T>>({ loading: false, error: true, data: null })),
    startWith(loadingState<T>()),
  );
}
