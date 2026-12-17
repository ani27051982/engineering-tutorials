/**
 * Demo component that switches between lazy and priority images rendered with
 * NgOptimizedImage and inspects the attributes it set.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf, NgOptimizedImage } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, ViewChild } from '@angular/core';

/** The attributes NgOptimizedImage wrote on the rendered <img>. */
export interface ImageAttributes {
  loading: string | null;
  fetchpriority: string | null;
  src: string | null;
}

/**
 * NgOptimizedImage is stable in Angular 15. `ngSrc` instead of `src` makes the
 * directive require width and height (no layout shift), lazy-load by default,
 * and switch to eager loading with fetchpriority="high" for `priority`
 * images. The image is a local asset, so the demo works offline.
 */
@Component({
  selector: 'app-optimized-image-demo',
  standalone: true,
  imports: [NgOptimizedImage, NgIf],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2><code>NgOptimizedImage</code> is stable</h2>
      <p>Switch between a normal and a <code>priority</code> image and inspect what the directive rendered.</p>
      <button type="button" [attr.aria-pressed]="!priority" (click)="show(false)">Lazy image</button>
      <button type="button" [attr.aria-pressed]="priority" (click)="show(true)">Priority image</button>
      <p>
        <img *ngIf="!priority" #image ngSrc="/assets/tutorial-badge.svg" width="160" height="80" alt="Tutorial badge" />
        <img *ngIf="priority" #image ngSrc="/assets/tutorial-badge.svg" width="160" height="80" alt="Tutorial badge" priority />
      </p>
      <button type="button" (click)="inspect()">Inspect the img element</button>
      <p>Rendered: <output data-testid="image-attributes">{{ attributes ? describe(attributes) : 'not inspected yet' }}</output></p>
    </section>
  `,
})
export class OptimizedImageDemoComponent {
  @ViewChild('image') image?: ElementRef<HTMLImageElement>;
  priority = false;
  attributes: ImageAttributes | null = null;

  show(priority: boolean): void {
    this.priority = priority;
    this.attributes = null;
  }

  /** Reads the attributes from the DOM, i.e. what the directive really did. */
  inspect(): void {
    const img = this.image?.nativeElement;
    this.attributes = img
      ? { loading: img.getAttribute('loading'), fetchpriority: img.getAttribute('fetchpriority'), src: img.getAttribute('src') }
      : null;
  }

  describe(a: ImageAttributes): string {
    return `loading=${a.loading}, fetchpriority=${a.fetchpriority}, src=${a.src}`;
  }
}
