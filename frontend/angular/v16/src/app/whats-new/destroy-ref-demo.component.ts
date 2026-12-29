/**
 * Demo showing takeUntilDestroyed and DestroyRef.onDestroy closing a listener's
 * subscription when the listener component is destroyed.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor, NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, Injectable, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subject } from 'rxjs';

/** A message stream shared by the demo and its listener. Provided by the demo, so each demo has its own. */
@Injectable()
export class DemoBus {
  private counter = 0;
  readonly messages = new Subject<number>();
  /** Lines both components append to. */
  readonly log = signal<string[]>([]);

  /** Sends the next numbered message. */
  send(): void {
    this.counter += 1;
    this.write(`sent #${this.counter}`);
    this.messages.next(this.counter);
  }

  /** Adds a line to the log. */
  write(line: string): void {
    this.log.update((lines) => [...lines, line]);
  }
}

/**
 * Subscribes in its constructor and never calls unsubscribe():
 * takeUntilDestroyed() does it when the component is destroyed, and
 * DestroyRef.onDestroy() runs a callback at the same moment. Both are new in
 * 16 and work in a plain function too, where there is no class to give an
 * ngOnDestroy method.
 */
@Component({
  selector: 'app-listener',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p class="muted">Listener is subscribed.</p>`,
})
export class ListenerComponent {
  constructor() {
    const bus = inject(DemoBus);
    bus.messages.pipe(takeUntilDestroyed()).subscribe((n) => bus.write(`listener got #${n}`));
    inject(DestroyRef).onDestroy(() => bus.write('listener destroyed, subscription closed'));
  }
}

/** Shows and hides the listener and sends messages, so you can watch the subscription end. */
@Component({
  selector: 'app-destroy-ref-demo',
  standalone: true,
  imports: [NgFor, NgIf, ListenerComponent],
  providers: [DemoBus],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button type="button" (click)="bus.send()">Send message</button>
    <button type="button" (click)="listening.set(!listening())">{{ listening() ? 'Destroy listener' : 'Create listener' }}</button>
    <app-listener *ngIf="listening()" />
    <ol data-testid="destroy-log">
      <li *ngFor="let line of bus.log()">{{ line }}</li>
    </ol>
  `,
})
export class DestroyRefDemoComponent {
  readonly bus = inject(DemoBus);
  readonly listening = signal(true);
}
