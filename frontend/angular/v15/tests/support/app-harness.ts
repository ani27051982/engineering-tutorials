/**
 * Boots the whole app in jsdom for the integration tests: the real routes
 * (lazy components and lazy Routes arrays), the real AppComponent shell,
 * HttpClient with the real functional interceptor, and only the network
 * replaced by HttpTestingController.
 *
 * Each Angular version has its own copy of this file, because the way an app
 * is assembled is exactly what changes between versions; the integration
 * specs that use it are the same in every version. Here it mirrors main.ts:
 * the same provide* functions, plus provideHttpClientTesting().
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideLocationMocks } from '@angular/common/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router, TitleStrategy } from '@angular/router';

import { AppComponent } from '../../src/app/app.component';
import { routes } from '../../src/app/app.routes';
import { apiInterceptor } from '../../src/app/core/http/api.interceptor';
import { TutorialTitleStrategy } from '../../src/app/core/tutorial-title.strategy';

/** A running app and the handles a test needs to drive it. */
export interface AppHarness {
  fixture: ComponentFixture<AppComponent>;
  /** The app's root element (the shell with the nav and the routed page). */
  root: HTMLElement;
  router: Router;
  /** The fake network: expectOne(url).flush(body) answers a request. */
  http: HttpTestingController;
  /** Navigates like typing a URL, then waits for lazy loading and rendering. */
  navigate(url: string): Promise<void>;
  /** Clicks an element, then waits for any navigation and rendering. */
  click(el: HTMLElement): Promise<void>;
  /** Runs change detection and waits until Angular has nothing left to do. */
  settle(): Promise<void>;
  /** The current URL path, e.g. '/login'. */
  path(): string;
}

/** Configures TestBed like main.ts configures the app and opens `url`. */
export async function startApp(url = '/'): Promise<AppHarness> {
  TestBed.configureTestingModule({
    // A standalone root component is imported, not declared.
    imports: [AppComponent],
    providers: [
      provideRouter(routes),
      // A fake Location (what RouterTestingModule used to set up): no real history changes in jsdom.
      provideLocationMocks(),
      provideHttpClient(withInterceptors([apiInterceptor])),
      // Must come after provideHttpClient(): it swaps the real backend for the fake one.
      provideHttpClientTesting(),
      { provide: TitleStrategy, useClass: TutorialTitleStrategy },
    ],
  });
  const fixture = TestBed.createComponent(AppComponent);
  const router = TestBed.inject(Router);

  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  const harness: AppHarness = {
    fixture,
    root: fixture.nativeElement as HTMLElement,
    router,
    http: TestBed.inject(HttpTestingController),
    settle,
    async navigate(target: string) {
      await fixture.ngZone!.run(() => router.navigateByUrl(target));
      await settle();
    },
    async click(el: HTMLElement) {
      el.click();
      await settle();
    },
    path: () => router.url,
  };
  await harness.navigate(url);
  return harness;
}
