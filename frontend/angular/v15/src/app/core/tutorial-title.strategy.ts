/**
 * Custom router TitleStrategy that appends the Angular version tutorial suffix
 * to each route's title.
 *
 * @author Animesh Kumar Dubey
 */
import { inject, Injectable, VERSION } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { RouterStateSnapshot, TitleStrategy } from '@angular/router';

/** The document title suffix, e.g. "Todos · Angular 15 tutorial". */
export const TITLE_SUFFIX = `Angular ${VERSION.major} tutorial`;

/**
 * Turns a route's `title` ("Todos") into the document title
 * ("Todos · Angular 15 tutorial"). main.ts provides it in place of the
 * router's default strategy.
 *
 * buildTitle() returns the title of the deepest active route that has one.
 */
@Injectable({ providedIn: 'root' })
export class TutorialTitleStrategy extends TitleStrategy {
  // inject() in a field initializer: no constructor needed just for injection.
  private readonly title = inject(Title);

  override updateTitle(snapshot: RouterStateSnapshot): void {
    const page = this.buildTitle(snapshot);
    this.title.setTitle(page ? `${page} · ${TITLE_SUFFIX}` : TITLE_SUFFIX);
  }
}
