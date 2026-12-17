/**
 * Unit tests for load-state.
 *
 * @author Animesh Kumar Dubey
 */
import { of, Subject, throwError } from 'rxjs';
import { toArray } from 'rxjs/operators';

import { LoadState, toLoadState } from '../../src/app/shared/load-state';

describe('toLoadState', () => {
  it('starts loading, then carries the data', (done) => {
    toLoadState(of([1, 2]))
      .pipe(toArray())
      .subscribe((states: LoadState<number[]>[]) => {
        expect(states).toEqual([
          { loading: true, error: false, data: null },
          { loading: false, error: false, data: [1, 2] },
        ]);
        done();
      });
  });

  it('turns an error into an error state instead of failing the stream', () => {
    const seen: LoadState<unknown>[] = [];
    let failed = false;
    toLoadState(throwError(new Error('offline'))).subscribe({ next: (s) => seen.push(s), error: () => (failed = true) });
    expect(failed).toBe(false);
    expect(seen[seen.length - 1]).toEqual({ loading: false, error: true, data: null });
  });

  it('stays loading until the source emits', () => {
    const source = new Subject<string>();
    const seen: LoadState<string>[] = [];
    toLoadState(source).subscribe((s) => seen.push(s));
    expect(seen).toEqual([{ loading: true, error: false, data: null }]);
    source.next('done');
    expect(seen[1].data).toBe('done');
  });
});
