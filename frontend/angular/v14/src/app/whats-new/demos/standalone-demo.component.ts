/**
 * Standalone demo pairing a standalone like-button component with a host
 * component that imports it directly, without any NgModule.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';

/**
 * A standalone component (Angular 14, developer preview): `standalone: true`
 * and no NgModule declares it. Whoever uses it imports the class itself.
 */
@Component({
  selector: 'app-like-button',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<button type="button" (click)="liked.emit()">Like ({{ count }})</button>`,
})
export class LikeButtonComponent {
  @Input() count = 0;
  @Output() readonly liked = new EventEmitter<void>();
}

/**
 * Uses LikeButtonComponent by listing it in its own `imports`, the way an
 * NgModule would. This whole page is standalone too: the router loads it
 * with `loadComponent`, so the What's new lesson has no NgModule at all.
 */
@Component({
  selector: 'app-standalone-demo',
  standalone: true,
  imports: [LikeButtonComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>Standalone components <small>(developer preview)</small></h2>
      <p>The button is a standalone component imported straight into this one: no NgModule declares either.</p>
      <app-like-button [count]="likes" (liked)="likes = likes + 1"></app-like-button>
    </section>
  `,
})
export class StandaloneDemoComponent {
  likes = 0;
}
