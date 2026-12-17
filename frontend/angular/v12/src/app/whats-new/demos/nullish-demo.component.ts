/**
 * Demo component comparing the nullish coalescing operator with logical OR in
 * templates across several stock values.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';

/** A value the demo can switch between, with a label for its button. */
export interface NullishChoice {
  label: string;
  value: number | null;
}

/** The values to try: only null should fall back with `??`. */
export const NULLISH_CHOICES: NullishChoice[] = [
  { label: '3 in stock', value: 3 },
  { label: '0 in stock', value: 0 },
  { label: 'Unknown (null)', value: null },
];

/**
 * Angular 12 accepts the nullish coalescing operator `??` in templates.
 * `a ?? b` falls back only when `a` is null or undefined, whereas `a || b`
 * also throws away legitimate falsy values such as 0 or ''.
 */
@Component({
  selector: 'app-nullish-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>Nullish coalescing (<code>??</code>) in templates</h2>
      <p>
        Templates now understand <code>??</code>. Pick a stock level and compare it with <code>||</code>,
        which also replaces a real 0.
      </p>
      <button
        *ngFor="let choice of choices"
        type="button"
        [attr.aria-pressed]="stock === choice.value"
        (click)="stock = choice.value"
      >{{ choice.label }}</button>
      <p>With <code>??</code>: <output data-testid="nullish-result">{{ stock ?? 'unknown' }}</output></p>
      <p>With <code>||</code>: <output data-testid="or-result">{{ stock || 'unknown' }}</output></p>
    </section>
  `,
})
export class NullishDemoComponent {
  readonly choices = NULLISH_CHOICES;
  /** Starts at 0: the case where `||` gives the wrong answer. */
  stock: number | null = 0;
}
