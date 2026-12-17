/**
 * Demo that turns a signal into an observable for debouncing and back into a
 * signal with toSignal for display.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { debounceTime, map } from 'rxjs';

/** How long the demo waits after the last keystroke. */
export const DEBOUNCE_MS = 300;

/**
 * toObservable() and toSignal() (@angular/core/rxjs-interop, developer
 * preview in 16): a signal goes out to RxJS for time-based work that signals
 * cannot express (debounce), and comes back as a signal for the template.
 */
@Component({
  selector: 'app-interop-demo',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <label>Type something <input data-testid="interop-input" [value]="text()" (input)="onInput($event)" /></label>
    <p>Signal now: <code data-testid="interop-live">{{ text() }}</code></p>
    <p>After {{ debounceMs }} ms of quiet: <code data-testid="interop-debounced">{{ settled() }}</code></p>
  `,
})
export class InteropDemoComponent {
  readonly debounceMs = DEBOUNCE_MS;
  /** Updated on every keystroke. */
  readonly text = signal('');
  /** The text, upper-cased, once typing pauses. */
  readonly settled = toSignal(
    toObservable(this.text).pipe(
      debounceTime(DEBOUNCE_MS),
      map((t) => t.trim().toUpperCase()),
    ),
    { initialValue: '' },
  );

  /** Copies the input's value into the signal. */
  onInput(event: Event): void {
    this.text.set((event.target as HTMLInputElement).value);
  }
}
