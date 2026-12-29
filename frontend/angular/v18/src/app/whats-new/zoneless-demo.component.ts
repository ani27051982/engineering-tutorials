/**
 * Demo contrasting a signal with a plain field updated in a timer to show how
 * zoneless change detection re-renders.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, input, signal } from '@angular/core';

/**
 * Zoneless change detection (experimental in 18). Without zone.js nothing
 * patches setTimeout, so Angular does not re-render just because a timer
 * fired. A signal write schedules rendering by itself; a plain field changed
 * in a timer stays stale on screen until something else triggers a render.
 */
@Component({
  selector: 'app-zoneless-demo',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p>
      Signal: <strong data-testid="zoneless-signal">{{ fromSignal() }}</strong> ·
      plain field: <strong data-testid="zoneless-field">{{ fromField }}</strong>
    </p>
    <button type="button" (click)="addToSignal()">Add 1 to the signal after {{ delayMs() }} ms</button>
    <button type="button" (click)="addToField()">Add 1 to the field after {{ delayMs() }} ms</button>
    <button type="button" (click)="rerender()">Just re-render</button>
    <p class="muted">
      The signal's timer updates the screen, the field's timer does not: the field has changed, but nothing told Angular.
      "Just re-render" is a click handler, and every template event triggers change detection, so then the field catches
      up. So does it when the signal changes, because that renders the whole view.
    </p>
  `,
})
export class ZonelessDemoComponent {
  /** How long the timer waits (an input so tests can shorten it). */
  readonly delayMs = input(500);
  readonly fromSignal = signal(0);
  /** Deliberately not a signal. */
  fromField = 0;

  /** Does nothing: the click itself is what makes Angular check this view. */
  rerender(): void {}

  /** A timer that writes the signal, which schedules a render. */
  addToSignal(): void {
    setTimeout(() => this.fromSignal.update((n) => n + 1), this.delayMs());
  }

  /** A timer that changes the plain field, which nothing notices. */
  addToField(): void {
    setTimeout(() => (this.fromField += 1), this.delayMs());
  }
}
