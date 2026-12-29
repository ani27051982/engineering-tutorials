/**
 * Helper that wraps a one-shot request observable in a loading, error and data
 * state for templates.
 *
 * @author Animesh Kumar Dubey
 */
import { Observable, of } from 'rxjs';
import { catchError, map, startWith } from 'rxjs/operators';

/** What a template needs to show a request: still loading, failed, or the data. */
export interface LoadState<T> {
  loading: boolean;
  error: boolean;
  data: T | null;
}

/**
 * Wraps a one-shot request so the template can render all three states from
 * one async pipe. catchError turns a failed request into the error state;
 * without it the error would end the stream (and the view model that combines
 * it with the filters and the cart), and the page would stay on "Loading…".
 */
export function toLoadState<T>(source: Observable<T>): Observable<LoadState<T>> {
  return source.pipe(
    map((data): LoadState<T> => ({ loading: false, error: false, data })),
    catchError(() => of<LoadState<T>>({ loading: false, error: true, data: null })),
    startWith<LoadState<T>>({ loading: true, error: false, data: null }),
  );
}
