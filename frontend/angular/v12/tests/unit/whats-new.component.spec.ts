/**
 * Unit tests for whats-new.component.
 *
 * @author Animesh Kumar Dubey
 */
import { HTTP_INTERCEPTORS } from '@angular/common/http';
import { HttpClientTestingModule, HttpTestingController } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';

import { ApiInterceptor } from '../../src/app/core/api.interceptor';
import { SharedModule } from '../../src/app/shared/shared.module';
import { HttpContextDemoComponent } from '../../src/app/whats-new/demos/http-context-demo.component';
import { MinMaxDemoComponent } from '../../src/app/whats-new/demos/min-max-demo.component';
import { NullishDemoComponent } from '../../src/app/whats-new/demos/nullish-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byLabel, byTestId, heading, textOf, typeInto } from '../support/dom';
import { APP_TITLE } from '../support/version';

describe("What's new in Angular 12", () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [SharedModule, FormsModule, HttpClientTestingModule],
      declarations: [WhatsNewComponent, NullishDemoComponent, MinMaxDemoComponent, HttpContextDemoComponent],
      providers: [{ provide: HTTP_INTERCEPTORS, useClass: ApiInterceptor, multi: true }],
    });
  });

  it('renders the heading and one demo per feature', () => {
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture)).toBe(`What's new in ${APP_TITLE}`);
    expect(allByTestId(fixture, 'whatsnew-demo')).toHaveLength(3);
  });

  describe('nullish coalescing demo', () => {
    let fixture: ComponentFixture<NullishDemoComponent>;
    beforeEach(() => {
      fixture = TestBed.createComponent(NullishDemoComponent);
      fixture.detectChanges();
    });

    it('keeps 0 with ?? but replaces it with ||', () => {
      expect(textOf(byTestId(fixture, 'nullish-result'))).toBe('0');
      expect(textOf(byTestId(fixture, 'or-result'))).toBe('unknown');
    });

    it('falls back with both operators for null', () => {
      button(fixture, 'Unknown (null)').click();
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'nullish-result'))).toBe('unknown');
      expect(textOf(byTestId(fixture, 'or-result'))).toBe('unknown');
      expect(button(fixture, 'Unknown (null)').getAttribute('aria-pressed')).toBe('true');
    });
  });

  describe('min/max demo', () => {
    async function enter(value: string): Promise<string> {
      const fixture = TestBed.createComponent(MinMaxDemoComponent);
      fixture.detectChanges();
      await fixture.whenStable();
      typeInto(byLabel(fixture, 'Quantity (1 to 5)'), value);
      fixture.detectChanges();
      return textOf(byTestId(fixture, 'minmax-status'));
    }

    it('accepts a value in range', async () => {
      expect(await enter('4')).toBe('Valid quantity');
    });

    it('reports the min and max errors', async () => {
      expect(await enter('0')).toBe('Too small: the minimum is 1');
      expect(await enter('9')).toBe('Too large: the maximum is 5');
    });
  });

  it('HttpContext demo: the interceptor logs the label sent with the request', () => {
    const fixture = TestBed.createComponent(HttpContextDemoComponent);
    fixture.detectChanges();
    button(fixture, 'Send a labelled request').click();
    TestBed.inject(HttpTestingController).expectOne('/api/products.json').flush([]);
    fixture.detectChanges();
    expect(textOf(byTestId(fixture, 'http-log'))).toBe(
      'GET /api/products.json: label "what\'s new demo", header angular-v12',
    );
  });
});
