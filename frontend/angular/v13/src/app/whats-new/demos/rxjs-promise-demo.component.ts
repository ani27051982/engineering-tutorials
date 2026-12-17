/**
 * Demo component converting observables to promises with RxJS 7 firstValueFrom
 * and lastValueFrom, including the empty-stream rejection.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, ChangeDetectorRef, Component } from '@angular/core';
import { EMPTY, firstValueFrom, lastValueFrom, of } from 'rxjs';

/** The stream the demo converts to promises: three values, then complete. */
export const COUNTDOWN$ = of(3, 2, 1);

/**
 * Angular 13 moved to RxJS 7. Its firstValueFrom / lastValueFrom replace the
 * deprecated `toPromise()`, and say which value you get. They also reject
 * with an EmptyError when the stream completes with no value at all, where
 * toPromise() quietly resolved to undefined.
 */
@Component({
  selector: 'app-rxjs-promise-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>RxJS 7: <code>firstValueFrom</code> and <code>lastValueFrom</code></h2>
      <p>Await the stream <code>of(3, 2, 1)</code>, or an empty stream, as a promise.</p>
      <button type="button" (click)="first()">firstValueFrom</button>
      <button type="button" (click)="last()">lastValueFrom</button>
      <button type="button" (click)="empty()">lastValueFrom(EMPTY)</button>
      <p>Result: <output data-testid="rxjs-result">{{ result }}</output></p>
    </section>
  `,
})
export class RxjsPromiseDemoComponent {
  result = 'press a button';

  constructor(private readonly cdr: ChangeDetectorRef) {}

  async first(): Promise<void> {
    this.show(`resolved with ${await firstValueFrom(COUNTDOWN$)}`);
  }

  async last(): Promise<void> {
    this.show(`resolved with ${await lastValueFrom(COUNTDOWN$)}`);
  }

  async empty(): Promise<void> {
    try {
      await lastValueFrom(EMPTY);
    } catch (e) {
      this.show(`rejected with ${(e as Error).name}`);
    }
  }

  /** The value arrives after an await, so OnPush must be told about it. */
  private show(text: string): void {
    this.result = text;
    this.cdr.markForCheck();
  }
}
