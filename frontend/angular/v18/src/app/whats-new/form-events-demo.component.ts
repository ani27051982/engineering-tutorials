/**
 * Demo logging the value, status, touched and pristine events emitted by a form
 * control's unified events stream.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  FormControl,
  PristineChangeEvent,
  ReactiveFormsModule,
  StatusChangeEvent,
  TouchedChangeEvent,
  ValueChangeEvent,
  Validators,
} from '@angular/forms';

/**
 * `control.events` (Angular 18): one observable for every kind of state
 * change, where before there were only valueChanges and statusChanges and no
 * way at all to hear about touched or pristine.
 */
@Component({
  selector: 'app-form-events-demo',
  standalone: true,
  imports: [ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <label>Nickname (3+ letters) <input data-testid="events-input" [formControl]="nickname" /></label>
    <button type="button" (click)="nickname.reset()">Reset</button>
    <ol data-testid="events-log">
      @for (line of log(); track $index) {
        <li>{{ line }}</li>
      }
    </ol>
  `,
})
export class FormEventsDemoComponent {
  readonly nickname = new FormControl('', { nonNullable: true, validators: [Validators.minLength(3)] });
  /** The latest events, newest last. */
  readonly log = signal<string[]>([]);

  constructor() {
    this.nickname.events.pipe(takeUntilDestroyed()).subscribe((event) => {
      this.log.update((lines) => [...lines, describe(event)].slice(-6));
    });
  }
}

/** One readable line per event type. */
function describe(event: unknown): string {
  if (event instanceof ValueChangeEvent) return `value: "${event.value as string}"`;
  if (event instanceof StatusChangeEvent) return `status: ${event.status}`;
  if (event instanceof TouchedChangeEvent) return `touched: ${event.touched}`;
  if (event instanceof PristineChangeEvent) return `pristine: ${event.pristine}`;
  return 'other event';
}
