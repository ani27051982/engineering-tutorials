/**
 * Standalone demo of typed reactive forms showing how non-nullable and nullable
 * controls differ after a reset.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';

/**
 * Typed reactive forms (Angular 14). The form below is a
 * `FormGroup<{ name: FormControl<string>; nickname: FormControl<string | null> }>`:
 * `name` is non-nullable (reset() restores the initial 'Ada'), `nickname` keeps the old
 * behaviour (reset() sets null), and the compiler knows both types.
 */
@Component({
  selector: 'app-typed-forms-demo',
  standalone: true,
  imports: [ReactiveFormsModule, NgIf],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>Typed reactive forms</h2>
      <p>
        Type in both fields, then reset. The non-nullable control goes back to its initial value,
        <code>'Ada'</code>; the nullable one becomes <code>null</code>, and its type says so.
      </p>
      <form [formGroup]="form">
        <label for="typed-name">Name (FormControl&lt;string&gt;)</label>
        <input id="typed-name" formControlName="name" />
        <label for="typed-nickname">Nickname (FormControl&lt;string | null&gt;)</label>
        <input id="typed-nickname" formControlName="nickname" />
        <button type="button" (click)="form.reset()">Reset</button>
      </form>
      <p>getRawValue(): <output data-testid="typed-value">{{ describe() }}</output></p>
    </section>
  `,
})
export class TypedFormsDemoComponent {
  readonly form = new FormGroup({
    name: new FormControl('Ada', { nonNullable: true }),
    nickname: new FormControl('ada'),
  });

  /** The raw value as JSON; `null` shows up for the nullable control after a reset. */
  describe(): string {
    // The type is { name: string; nickname: string | null }: no casts needed.
    const value: { name: string; nickname: string | null } = this.form.getRawValue();
    return JSON.stringify(value);
  }
}
