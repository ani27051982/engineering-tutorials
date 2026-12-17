/**
 * Unit tests for whats-new.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';

import { SharedModule } from '../../src/app/shared/shared.module';
import { DynamicComponentDemoComponent } from '../../src/app/whats-new/demos/dynamic-component-demo.component';
import { GreetingCardComponent } from '../../src/app/whats-new/demos/greeting-card.component';
import { RxjsPromiseDemoComponent } from '../../src/app/whats-new/demos/rxjs-promise-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byTestId, heading, textOf, textsByTestId } from '../support/dom';
import { APP_TITLE } from '../support/version';

describe("What's new in Angular 13", () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [SharedModule],
      declarations: [WhatsNewComponent, DynamicComponentDemoComponent, GreetingCardComponent, RxjsPromiseDemoComponent],
    });
  });

  it('renders the heading and one demo per feature', () => {
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture)).toBe(`What's new in ${APP_TITLE}`);
    expect(allByTestId(fixture, 'whatsnew-demo')).toHaveLength(2);
  });

  describe('createComponent demo', () => {
    let fixture: ComponentFixture<DynamicComponentDemoComponent>;
    beforeEach(() => {
      fixture = TestBed.createComponent(DynamicComponentDemoComponent);
      fixture.detectChanges();
    });

    it('creates a component per click, passing it a value', () => {
      button(fixture, 'Add a card').click();
      button(fixture, 'Add a card').click();
      fixture.detectChanges();
      expect(textsByTestId(fixture, 'greeting-card')).toEqual(['Card 1, created at run time', 'Card 2, created at run time']);
      expect(textOf(byTestId(fixture, 'card-count'))).toBe('2 cards');
    });

    it('destroys the created components on clear', () => {
      button(fixture, 'Add a card').click();
      button(fixture, 'Remove all cards').click();
      fixture.detectChanges();
      expect(allByTestId(fixture, 'greeting-card')).toHaveLength(0);
      expect(fixture.componentInstance.host.length).toBe(0);
    });
  });

  describe('RxJS 7 demo', () => {
    async function press(name: string): Promise<string> {
      const fixture = TestBed.createComponent(RxjsPromiseDemoComponent);
      fixture.detectChanges();
      button(fixture, name).click();
      await fixture.whenStable();
      fixture.detectChanges();
      return textOf(byTestId(fixture, 'rxjs-result'));
    }

    it('firstValueFrom resolves with the first value', async () => {
      expect(await press('firstValueFrom')).toBe('resolved with 3');
    });

    it('lastValueFrom resolves with the last value', async () => {
      expect(await press('lastValueFrom')).toBe('resolved with 1');
    });

    it('lastValueFrom rejects for a stream that never emits', async () => {
      expect(await press('lastValueFrom(EMPTY)')).toBe('rejected with EmptyError');
    });
  });
});
