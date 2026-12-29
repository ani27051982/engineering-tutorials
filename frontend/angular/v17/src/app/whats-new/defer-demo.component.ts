/**
 * Demo deferring a prime number table component with @defer on interaction,
 * including placeholder, loading and error blocks.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';

import { PrimeTableComponent } from './prime-table.component';

/**
 * Deferrable views (Angular 17): `@defer (on interaction)` shows the
 * placeholder until it is clicked, then fetches the deferred component's
 * chunk (showing @loading meanwhile) and renders it.
 *
 * PrimeTableComponent has a file of its own because the compiler defers a
 * component by turning its `import` into a dynamic `import()`. Declared in this
 * file it would sit in the page's chunk, and @defer would only hide it.
 */
@Component({
  selector: 'app-defer-demo',
  standalone: true,
  imports: [PrimeTableComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @defer (on interaction) {
      <app-prime-table [count]="12" />
    } @placeholder {
      <button type="button">Load the prime table</button>
    } @loading {
      <p>Loading…</p>
    } @error {
      <p role="alert">Could not load the table</p>
    }
  `,
})
export class DeferDemoComponent {}
