/**
 * Custom router TitleStrategy that appends the Angular version tutorial suffix
 * to each route's title.
 *
 * @author Animesh Kumar Dubey
 */
import { inject, Injectable, VERSION } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { RouterStateSnapshot, TitleStrategy } from '@angular/router';

/** The document title suffix, e.g. "Todos · Angular 14 tutorial". */
export const TITLE_SUFFIX = `Angular ${VERSION.major} tutorial`;

/**
 * Turns a route's `title` ("Todos") into the document title
 * ("Todos · Angular 14 tutorial"). TitleStrategy is new in Angular 14;
 * AppModule provides this class in place of the router's default.
 *
 * buildTitle() returns the title of the deepest active route that has one.
 */
@Injectable({ providedIn: 'root' })
export class TutorialTitleStrategy extends TitleStrategy {
  // inject() in a field initializer: new in Angular 14 for any class that
  // Angular instantiates, so no constructor is needed just for injection.
  private readonly title = inject(Title);

  override updateTitle(snapshot: RouterStateSnapshot): void {
    const page = this.buildTitle(snapshot);
    this.title.setTitle(page ? `${page} · ${TITLE_SUFFIX}` : TITLE_SUFFIX);
  }
}
