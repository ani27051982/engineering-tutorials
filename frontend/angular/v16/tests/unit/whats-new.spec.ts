/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { DestroyRefDemoComponent } from '../../src/app/whats-new/destroy-ref-demo.component';
import { InputsDemoComponent } from '../../src/app/whats-new/inputs-demo.component';
import { DEBOUNCE_MS, InteropDemoComponent } from '../../src/app/whats-new/interop-demo.component';
import { SignalsDemoComponent } from '../../src/app/whats-new/signals-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byTestId, heading, settle, textsByTestId, typeInto } from '../helpers';

describe("What's new in 16", () => {
  it('renders the heading and one demo per feature', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture.nativeElement)).toBe("What's new in Angular 16");
    expect(allByTestId(fixture.nativeElement, 'whatsnew-demo')).toHaveLength(5);
  });

  it('signals demo: computed values follow the signal and the effect logs each value', async () => {
    const fixture = TestBed.createComponent(SignalsDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    button(root, 'Increment').click();
    await settle(fixture);
    button(root, 'Increment').click();
    await settle(fixture);
    expect(byTestId(root, 'signal-count')?.textContent).toBe('2');
    expect(byTestId(root, 'signal-doubled')?.textContent).toBe('4');
    expect(byTestId(root, 'signal-parity')?.textContent).toBe('even');
    expect(textsByTestId(root, 'signal-log').join()).toContain('count is 2');
    button(root, 'Reset').click();
    await settle(fixture);
    expect(byTestId(root, 'signal-count')?.textContent).toBe('0');
  });

  it('interop demo: the debounced signal updates only after the pause', fakeAsync(() => {
    const fixture = TestBed.createComponent(InteropDemoComponent);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    typeInto(byTestId<HTMLInputElement>(root, 'interop-input')!, ' hello ');
    fixture.detectChanges();
    expect(byTestId(root, 'interop-live')?.textContent).toBe(' hello ');
    expect(byTestId(root, 'interop-debounced')?.textContent).toBe('');
    tick(DEBOUNCE_MS);
    fixture.detectChanges();
    expect(byTestId(root, 'interop-debounced')?.textContent).toBe('HELLO');
  }));

  it('inputs demo: the bare shout attribute becomes true and bound inputs update', () => {
    const fixture = TestBed.createComponent(InputsDemoComponent);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(textsByTestId(root, 'greeting')).toEqual(['HELLO, ADA!', 'Hello, Grace.']);
    typeInto(byTestId<HTMLInputElement>(root, 'greeting-name')!, 'Linus');
    byTestId<HTMLInputElement>(root, 'greeting-shout')!.click();
    fixture.detectChanges();
    expect(textsByTestId(root, 'greeting')[1]).toBe('HELLO, LINUS!');
  });

  it('DestroyRef demo: the listener stops receiving once destroyed', async () => {
    const fixture = TestBed.createComponent(DestroyRefDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    button(root, 'Send message').click();
    button(root, 'Destroy listener').click();
    await settle(fixture);
    button(root, 'Send message').click();
    await settle(fixture);
    const lines = Array.from(root.querySelectorAll('[data-testid="destroy-log"] li')).map((li) => li.textContent);
    expect(lines).toEqual([
      'sent #1',
      'listener got #1',
      'listener destroyed, subscription closed',
      'sent #2',
    ]);
  });
});
