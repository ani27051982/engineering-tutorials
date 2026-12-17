/**
 * Demo of required inputs and the booleanAttribute input transform, using a
 * greeting component with an optional shout flag.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, Input, booleanAttribute } from '@angular/core';

/**
 * A child with a required input and a transformed input.
 *
 * - `@Input({ required: true })` (16.0): `<app-greeting />` without `name`
 *   fails to compile.
 * - `@Input({ transform: booleanAttribute })` (16.1): the bare attribute
 *   `shout` (an empty string in HTML) becomes `true`, and "false" becomes false.
 */
@Component({
  selector: 'app-greeting',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p data-testid="greeting">{{ shout ? 'HELLO, ' + name.toUpperCase() + '!' : 'Hello, ' + name + '.' }}</p>`,
})
export class GreetingComponent {
  /** Who to greet. Required. */
  @Input({ required: true }) name!: string;
  /** Upper-case the greeting. Accepts the bare attribute thanks to booleanAttribute. */
  @Input({ transform: booleanAttribute }) shout = false;
}

/** Demo host: one static usage with the bare `shout` attribute, one bound to a form. */
@Component({
  selector: 'app-inputs-demo',
  standalone: true,
  imports: [GreetingComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <app-greeting name="Ada" shout />
    <label>Name <input data-testid="greeting-name" [value]="name" (input)="name = value($event)" /></label>
    <label><input type="checkbox" data-testid="greeting-shout" [checked]="shout" (change)="shout = !shout" /> shout</label>
    <app-greeting [name]="name" [shout]="shout" />
  `,
})
export class InputsDemoComponent {
  name = 'Grace';
  shout = false;

  /** Reads an input element's value from its event. */
  value(event: Event): string {
    return (event.target as HTMLInputElement).value;
  }
}
