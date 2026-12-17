/**
 * Unit tests for app.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ActivatedRouteSnapshot } from '@angular/router';

import { deepestTitle } from '../../src/app/app.component';

/** A minimal route snapshot chain: only `data` and `firstChild` are read. */
function chain(...titles: (string | undefined)[]): ActivatedRouteSnapshot {
  let child: ActivatedRouteSnapshot | null = null;
  for (const title of [...titles].reverse()) {
    child = { data: title === undefined ? {} : { title }, firstChild: child } as unknown as ActivatedRouteSnapshot;
  }
  return child!;
}

describe('deepestTitle', () => {
  it('uses the most deeply nested route title', () => {
    expect(deepestTitle(chain(undefined, 'Catalog', 'Details'))).toBe('Details');
  });

  it('falls back to a parent title when the leaf has none', () => {
    expect(deepestTitle(chain(undefined, 'Todos', undefined))).toBe('Todos');
  });

  it('returns undefined when no route has a title', () => {
    expect(deepestTitle(chain(undefined))).toBeUndefined();
  });
});
