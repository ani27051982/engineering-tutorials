/**
 * Entry point. Angular 12 boots an NgModule: platformBrowserDynamic() compiles
 * nothing at run time any more (the CLI compiled everything ahead of time with
 * Ivy), it just bootstraps AppModule and the component AppModule names in
 * `bootstrap`.
 *
 * @author Animesh Kumar Dubey
 */
import { enableProdMode } from '@angular/core';
import { platformBrowserDynamic } from '@angular/platform-browser-dynamic';

import { AppModule } from './app/app.module';
import { environment } from './environments/environment';

if (environment.production) {
  // Turns off dev-only checks such as the second change-detection pass.
  enableProdMode();
}

platformBrowserDynamic()
  .bootstrapModule(AppModule)
  .catch((err) => console.error(err));
