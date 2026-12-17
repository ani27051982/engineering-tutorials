/**
 * Demo of signal, computed and effect with a counter, derived doubled and
 * parity values, and an effect log.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, signal } from '@angular/core';

/**
 * signal(), computed() and effect(): Angular 16's reactive primitives
 * (developer preview in 16).
 *
 * - `count` is a writable signal: read it with count(), change it with set/update.
 * - `doubled` and `parity` are computed: cached, recomputed only when count changes.
 * - the effect runs once at start and again after every change, and keeps a log.
 */
@Component({
  selector: 'app-signals-demo',
  standalone: true,
  imports: [NgFor],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p>
      Count: <strong data-testid="signal-count">{{ count() }}</strong> ·
      doubled: <strong data-testid="signal-doubled">{{ doubled() }}</strong> ·
      <span data-testid="signal-parity">{{ parity() }}</span>
    </p>
    <button type="button" (click)="increment()">Increment</button>
    <button type="button" (click)="reset()">Reset</button>
    <p class="muted">effect() log:</p>
    <ol data-testid="signal-log">
      <li *ngFor="let line of log()">{{ line }}</li>
    </ol>
  `,
})
export class SignalsDemoComponent {
  readonly count = signal(0);
  readonly doubled = computed(() => this.count() * 2);
  readonly parity = computed(() => (this.count() % 2 === 0 ? 'even' : 'odd'));
  /** What the effect has seen. */
  readonly log = signal<string[]>([]);

  constructor() {
    // Effects are for side effects (logging, storage, DOM APIs). Writing to
    // another signal from one is blocked by default in 16 because it is an
    // easy way to build loops; allowSignalWrites opts in for this demo log.
    // Derived values belong in computed(), never in an effect.
    effect(
      () => {
        const value = this.count();
        this.log.update((lines) => [...lines, `count is ${value}`].slice(-5));
      },
      { allowSignalWrites: true },
    );
  }

  /** count + 1. */
  increment(): void {
    this.count.update((n) => n + 1);
  }

  /** Back to 0. */
  reset(): void {
    this.count.set(0);
  }
}
