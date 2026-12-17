/**
 * Application config that enables zoneless change detection and provides the
 * router with input binding and HttpClient with the activity interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { ApplicationConfig, provideExperimentalZonelessChangeDetection } from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';

import { routes } from './app.routes';
import { activityInterceptor } from './core/http/activity.interceptor';

/**
 * Everything the app provides, in one place. main.ts and the integration
 * tests use the same config, so the tests boot the real app.
 */
export const appConfig: ApplicationConfig = {
  providers: [
    // Zoneless change detection (still experimental in 19). zone.js is not loaded
    // at all (angular.json has "polyfills": []). Angular re-renders when a
    // signal read by a template changes, on template event listeners, on
    // markForCheck() and when the async pipe gets a value. Every piece of
    // state in this app is a signal, so nothing else is needed.
    provideExperimentalZonelessChangeDetection(),
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withInterceptors([activityInterceptor])),
  ],
};
