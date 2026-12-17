/**
 * Entry point. Angular 15 boots a standalone component directly: no
 * AppModule, no platformBrowserDynamic().bootstrapModule(). Everything the
 * app needs is listed here as providers, and each provide* function pulls in
 * only the code it uses, so the bundle can be tree-shaken.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { bootstrapApplication } from '@angular/platform-browser';
import { provideRouter, TitleStrategy } from '@angular/router';

import { AppComponent } from './app/app.component';
import { routes } from './app/app.routes';
import { apiInterceptor } from './app/core/http/api.interceptor';
import { TutorialTitleStrategy } from './app/core/tutorial-title.strategy';

bootstrapApplication(AppComponent, {
  providers: [
    provideRouter(routes),
    // Functional interceptors are plain functions passed to withInterceptors().
    provideHttpClient(withInterceptors([apiInterceptor])),
    { provide: TitleStrategy, useClass: TutorialTitleStrategy },
  ],
}).catch((err) => console.error(err));
