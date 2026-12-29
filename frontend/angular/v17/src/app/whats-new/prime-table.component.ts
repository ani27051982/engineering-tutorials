/**
 * Prime number table that the @defer demo loads on demand, with the function
 * that computes the primes.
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

/** The component the demo defers. Imported by defer-demo.component.ts and used only inside its @defer block, so it lands in its own chunk. */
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
