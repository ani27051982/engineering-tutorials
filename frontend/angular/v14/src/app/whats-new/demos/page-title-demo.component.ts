/**
 * Standalone demo component that reads the document title set from Route.title
 * through a reusable inject() helper function.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { Title } from '@angular/platform-browser';

/**
 * A reusable "inject function": inject() may be called in any injection
 * context, including a plain function that a field initializer calls
 * (Angular 14). It returns a reader for the current document title.
 */
export function injectDocumentTitle(): () => string {
  const title = inject(Title);
  return () => title.getTitle();
}

/**
 * Shows the document title the router set from this route's `title`
 * ("What's new"), formatted by TutorialTitleStrategy. Both Route.title and
 * TitleStrategy are new in Angular 14.
 */
@Component({
  selector: 'app-page-title-demo',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2><code>Route.title</code> and <code>inject()</code> functions</h2>
      <p>
        This route declares <code>title: "What's new"</code>; a TitleStrategy adds the suffix. The value below is read
        through <code>injectDocumentTitle()</code>, a plain function that calls <code>inject()</code>.
      </p>
      <button type="button" (click)="refresh()">Read the document title</button>
      <p>document.title: <output data-testid="page-title">{{ current }}</output></p>
    </section>
  `,
})
export class PageTitleDemoComponent {
  private readonly readTitle = injectDocumentTitle();
  current = this.readTitle();

  refresh(): void {
    this.current = this.readTitle();
  }
}
