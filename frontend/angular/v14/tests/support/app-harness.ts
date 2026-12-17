/**
 * Boots the whole app in jsdom for the integration tests: the real routes
 * (lazy modules included), the real AppComponent shell, HttpClient with the
 * real interceptor, and only the network replaced by HttpTestingController.
 *
 * Each Angular version has its own copy of this file, because the way an app
 * is assembled is exactly what changes between versions; the integration
 * specs that use it are the same in every version.
 *
 * @author Animesh Kumar Dubey
 */
import { HTTP_INTERCEPTORS } from '@angular/common/http';
import { HttpClientTestingModule, HttpTestingController } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, TitleStrategy } from '@angular/router';
import { RouterTestingModule } from '@angular/router/testing';

import { routes } from '../../src/app/app-routing.module';
import { AppComponent } from '../../src/app/app.component';
import { ApiInterceptor } from '../../src/app/core/api.interceptor';
import { TutorialTitleStrategy } from '../../src/app/core/tutorial-title.strategy';
import { HomeComponent } from '../../src/app/home/home.component';
import { SharedModule } from '../../src/app/shared/shared.module';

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

/** Configures the test module like AppModule does and opens `url`. */
export async function startApp(url = '/'): Promise<AppHarness> {
  TestBed.configureTestingModule({
    imports: [RouterTestingModule.withRoutes(routes), HttpClientTestingModule, SharedModule],
    declarations: [AppComponent, HomeComponent],
    providers: [
      { provide: HTTP_INTERCEPTORS, useClass: ApiInterceptor, multi: true },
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
