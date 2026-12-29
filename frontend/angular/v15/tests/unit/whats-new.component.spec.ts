/**
 * Unit tests for whats-new.component.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { AuthService } from '../../src/app/auth/auth.service';
import { apiInterceptor } from '../../src/app/core/http/api.interceptor';
import { FunctionalApisDemoComponent } from '../../src/app/whats-new/demos/functional-apis-demo.component';
import { HostDirectivesDemoComponent, ToggleDirective } from '../../src/app/whats-new/demos/host-directives-demo.component';
import { OptimizedImageDemoComponent } from '../../src/app/whats-new/demos/optimized-image-demo.component';
import WhatsNewDefault, { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byTestId, heading, textOf } from '../support/dom';
import { APP_TITLE } from '../support/version';

describe("What's new in Angular 15", () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    });
  });

  it('renders the heading and one demo per feature', () => {
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture)).toBe(`What's new in ${APP_TITLE}`);
    expect(allByTestId(fixture, 'whatsnew-demo')).toHaveLength(3);
  });

  it('is also the default export, which the router unwraps', () => {
    expect(WhatsNewDefault).toBe(WhatsNewComponent);
  });

  describe('directive composition demo', () => {
    let fixture: ComponentFixture<HostDirectivesDemoComponent>;
    let buttons: HTMLElement[];
    beforeEach(() => {
      fixture = TestBed.createComponent(HostDirectivesDemoComponent);
      fixture.detectChanges();
      buttons = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('app-favorite-button'));
    });

    it('applies the host directive: aria-pressed comes from ToggleDirective', () => {
      expect(buttons).toHaveLength(2);
      expect(buttons[0].getAttribute('aria-pressed')).toBe('false');
      expect(buttons[0].getAttribute('role')).toBe('button');
      expect(textOf(buttons[0])).toBe('☆ Save');
    });

    it('toggles on click and re-emits the output under its new name', () => {
      buttons[1].click();
      fixture.detectChanges();
      expect(buttons[1].getAttribute('aria-pressed')).toBe('true');
      expect(textOf(buttons[1])).toBe('★ Saved');
      expect(textOf(byTestId(fixture, 'favorite-log'))).toBe('Clean Code saved');
      buttons[1].click();
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'favorite-log'))).toBe('Clean Code removed');
    });

    it('works from the keyboard, as role="button" promises', () => {
      const press = (key: string) => {
        const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true });
        buttons[0].dispatchEvent(event);
        fixture.detectChanges();
        return event;
      };
      press('Enter');
      expect(buttons[0].getAttribute('aria-pressed')).toBe('true');
      // Space scrolls the page unless the button takes it.
      expect(press(' ').defaultPrevented).toBe(true);
      expect(buttons[0].getAttribute('aria-pressed')).toBe('false');
    });

    it('exposes the composed directive to the host component', () => {
      const debug = fixture.debugElement.query((d) => d.name === 'app-favorite-button');
      expect(debug.injector.get(ToggleDirective).on).toBe(false);
    });
  });

  describe('NgOptimizedImage demo', () => {
    function inspect(fixture: ComponentFixture<OptimizedImageDemoComponent>): string {
      button(fixture, 'Inspect the img element').click();
      fixture.detectChanges();
      return textOf(byTestId(fixture, 'image-attributes'));
    }

    it('lazy-loads by default and sets the size', () => {
      const fixture = TestBed.createComponent(OptimizedImageDemoComponent);
      fixture.detectChanges();
      const img = (fixture.nativeElement as HTMLElement).querySelector('img')!;
      expect(img.getAttribute('width')).toBe('160');
      expect(img.getAttribute('height')).toBe('80');
      expect(inspect(fixture)).toBe('loading=lazy, fetchpriority=auto, src=/assets/tutorial-badge.svg');
    });

    it('loads a priority image eagerly with high fetch priority', () => {
      const fixture = TestBed.createComponent(OptimizedImageDemoComponent);
      fixture.detectChanges();
      button(fixture, 'Priority image').click();
      fixture.detectChanges();
      expect(inspect(fixture)).toBe('loading=eager, fetchpriority=high, src=/assets/tutorial-badge.svg');
    });
  });

  describe('functional guard and interceptor demo', () => {
    let fixture: ComponentFixture<FunctionalApisDemoComponent>;
    beforeEach(() => {
      fixture = TestBed.createComponent(FunctionalApisDemoComponent);
      fixture.detectChanges();
    });

    it('runs the real guard: redirect when signed out, allowed when signed in', () => {
      button(fixture, 'Run authGuard').click();
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'guard-result'))).toBe('signed out: redirect to /login');
      TestBed.inject(AuthService).login('demo@example.com', 'Passw0rd!').subscribe();
      button(fixture, 'Run authGuard').click();
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'guard-result'))).toBe('signed in: allowed (true)');
    });

    it('shows the request the functional interceptor tagged', () => {
      button(fixture, 'Send a request').click();
      TestBed.inject(HttpTestingController).expectOne('/api/products.json').flush([]);
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'interceptor-log'))).toBe('GET /api/products.json with angular-v15');
    });
  });
});
