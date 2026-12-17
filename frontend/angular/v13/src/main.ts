/**
 * Entry point. Angular 13 still boots an NgModule, exactly like 12. What
 * changed is underneath: View Engine is gone, so every component (including
 * the ones in node_modules) is Ivy code and nothing has to be converted by
 * ngcc first.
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
