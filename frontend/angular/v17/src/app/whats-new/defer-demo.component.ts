/**
 * Demo deferring a prime number table component with @defer on interaction,
 * including placeholder, loading and error blocks.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/** The first `count` prime numbers, by trial division (deliberately "heavy" for a demo). */
export function firstPrimes(count: number): number[] {
  const primes: number[] = [];
  for (let n = 2; primes.length < count; n++) {
    if (primes.every((p) => n % p !== 0)) primes.push(n);
  }
  return primes;
}

/** The component the demo defers. Only referenced inside @defer, so it lands in its own chunk. */
@Component({
  selector: 'app-prime-table',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p data-testid="primes">First {{ count() }} primes: {{ primes().join(', ') }}</p>`,
})
export class PrimeTableComponent {
  readonly count = input(10);
  readonly primes = computed(() => firstPrimes(this.count()));
}

/**
 * Deferrable views (Angular 17): `@defer (on interaction)` shows the
 * placeholder until it is clicked, then fetches the deferred component's
 * chunk (showing @loading meanwhile) and renders it.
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
