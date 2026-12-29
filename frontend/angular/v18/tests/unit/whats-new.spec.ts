/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { FormEventsDemoComponent } from '../../src/app/whats-new/form-events-demo.component';
import { LetDemoComponent } from '../../src/app/whats-new/let-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { ZonelessDemoComponent } from '../../src/app/whats-new/zoneless-demo.component';
import { allByTestId, button, byTestId, heading, settle, text, typeInto } from '../helpers';

describe("What's new in 18", () => {
  it('renders the heading and one demo per feature', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture.nativeElement)).toBe("What's new in Angular 18");
    expect(allByTestId(fixture.nativeElement, 'whatsnew-demo')).toHaveLength(5);
  });

  it('zoneless demo: a timer shows a new signal value, but not a new plain field value', async () => {
    const fixture = TestBed.createComponent(ZonelessDemoComponent);
    fixture.componentRef.setInput('delayMs', 5);
    fixture.autoDetectChanges(); // let the zoneless scheduler render, as in the app
    await fixture.whenStable();
    const root: HTMLElement = fixture.nativeElement;
    const pressAndWait = async (name: string) => {
      button(root, name).click();
      await new Promise((resolve) => setTimeout(resolve, 20));
      await fixture.whenStable();
    };
    await pressAndWait('Add 1 to the signal after 5 ms');
    expect(byTestId(root, 'zoneless-signal')?.textContent).toBe('1');

    await pressAndWait('Add 1 to the field after 5 ms');
    expect(fixture.componentInstance.fromField).toBe(1);
    expect(byTestId(root, 'zoneless-field')?.textContent).toBe('0'); // changed, but nobody told Angular

    await pressAndWait('Just re-render');
    expect(byTestId(root, 'zoneless-field')?.textContent).toBe('1');
  });

  it('@let demo: each @let is recomputed from the signals on every render', async () => {
    const fixture = TestBed.createComponent(LetDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'let-total')?.textContent).toBe('$40.00');
    typeInto(byTestId<HTMLInputElement>(root, 'let-qty')!, '3');
    byTestId<HTMLInputElement>(root, 'let-member')!.click();
    await settle(fixture);
    expect(byTestId(root, 'let-total')?.textContent).toBe('$54.00');
  });

  it('ng-content demo: default content unless the parent projects some', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    const fixture = TestBed.createComponent(WhatsNewComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(text(byTestId(root, 'notice-output'))).toBe('Nothing here yet.');
    byTestId<HTMLInputElement>(root, 'notice-toggle')!.click();
    await settle(fixture);
    expect(text(byTestId(root, 'notice-output'))).toBe('You projected this text.');
  });

  it('form events demo: value, status, pristine and touched arrive on one stream', async () => {
    const fixture = TestBed.createComponent(FormEventsDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    const input = byTestId<HTMLInputElement>(root, 'events-input')!;
    typeInto(input, 'ab');
    input.dispatchEvent(new Event('blur'));
    await settle(fixture);
    const lines = Array.from(root.querySelectorAll('[data-testid="events-log"] li')).map((li) => li.textContent);
    expect(lines).toEqual(['pristine: false', 'value: "ab"', 'status: INVALID', 'touched: true']);
  });
});
