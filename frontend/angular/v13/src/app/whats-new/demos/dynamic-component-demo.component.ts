/**
 * Demo component that creates and clears greeting cards at run time with
 * ViewContainerRef.createComponent and no factory resolver.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, ViewChild, ViewContainerRef } from '@angular/core';

import { GreetingCardComponent } from './greeting-card.component';

/**
 * Angular 13 simplified dynamic component creation:
 * `ViewContainerRef.createComponent()` now takes the component class itself.
 *
 * Before (Angular 12 and earlier):
 *   const factory = this.resolver.resolveComponentFactory(GreetingCardComponent);
 *   this.host.createComponent(factory);
 *
 * Now ComponentFactoryResolver is no longer needed (it is deprecated in 13).
 */
@Component({
  selector: 'app-dynamic-component-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2><code>ViewContainerRef.createComponent(Component)</code></h2>
      <p>Each click creates a component at run time, without a ComponentFactoryResolver.</p>
      <button type="button" (click)="addCard()">Add a card</button>
      <button type="button" (click)="clear()">Remove all cards</button>
      <p data-testid="card-count">{{ count }} cards</p>
      <ng-container #host></ng-container>
    </section>
  `,
})
export class DynamicComponentDemoComponent {
  /** `static: true` makes the container available in ngOnInit, before the first click. */
  @ViewChild('host', { read: ViewContainerRef, static: true }) host!: ViewContainerRef;
  count = 0;

  /** Creates one more GreetingCardComponent in the container. */
  addCard(): void {
    const ref = this.host.createComponent(GreetingCardComponent);
    // Inputs are plain properties until Angular 14.1 adds ComponentRef.setInput().
    ref.instance.index = ++this.count;
  }

  /** Destroys every card the container holds. */
  clear(): void {
    this.host.clear();
    this.count = 0;
  }
}
