/**
 * Demo of a star rating built with input, input.required, model and output,
 * bound two-way to a parent signal.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, input, model, output, signal } from '@angular/core';

/**
 * A star rating built only from signal-based APIs:
 * - `label = input.required<string>()` (17.1, developer preview)
 * - `max = input(5)`: an optional signal input with a default
 * - `value = model(0)` (17.2, developer preview): writable, two-way bindable
 * - `committed = output<number>()` (17.3, developer preview)
 */
@Component({
  selector: 'app-rating',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span>{{ label() }}:</span>
    @for (star of stars(); track star) {
      <button type="button" [attr.aria-pressed]="star <= value()" (click)="pick(star)">{{ star }}★</button>
    }
  `,
})
export class RatingComponent {
  readonly label = input.required<string>();
  readonly max = input(5);
  readonly value = model(0);
  readonly committed = output<number>();
  readonly stars = computed(() => Array.from({ length: this.max() }, (_, i) => i + 1));

  /** Sets the value (which updates the parent's signal) and announces it. */
  pick(star: number): void {
    this.value.set(star);
    this.committed.emit(star);
  }
}

/** Demo host: `[(value)]="rating"` binds a model() to a signal in both directions. */
@Component({
  selector: 'app-signal-inputs-demo',
  standalone: true,
  imports: [RatingComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <app-rating label="This tutorial" [max]="5" [(value)]="rating" (committed)="commits.set(commits() + 1)" />
    <p>Parent signal: <strong data-testid="rating-value">{{ rating() }}</strong> · picks: <span data-testid="rating-commits">{{ commits() }}</span></p>
    <button type="button" (click)="rating.set(0)">Reset from the parent</button>
  `,
})
export class SignalInputsDemoComponent {
  readonly rating = signal(3);
  readonly commits = signal(0);
}
