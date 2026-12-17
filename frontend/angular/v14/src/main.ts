/**
 * Entry point. Angular 14 still boots an NgModule here; the standalone
 * alternative, bootstrapApplication(AppComponent), exists in 14 as a
 * developer preview and becomes the normal way in Angular 15.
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
