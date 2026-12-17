/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { AfterRenderEffectDemoComponent } from '../../src/app/whats-new/after-render-effect-demo.component';
import { LinkedSignalDemoComponent } from '../../src/app/whats-new/linked-signal-demo.component';
import { ResourceDemoComponent, fetchPerson } from '../../src/app/whats-new/resource-demo.component';
import { StandaloneDemoComponent } from '../../src/app/whats-new/standalone-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byTestId, heading, settle, text } from '../helpers';

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

describe("What's new in 19", () => {
  it('renders the heading and one demo per demoable feature', () => {
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture.nativeElement)).toBe("What's new in Angular 19");
    expect(allByTestId(fixture.nativeElement, 'whatsnew-demo')).toHaveLength(4);
  });

  it('linkedSignal demo: keeps a still-valid choice and resets an invalid one', async () => {
    const fixture = TestBed.createComponent(LinkedSignalDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'linked-choice')?.textContent).toBe('Royal Mail');
    button(root, 'Courier').click();
    button(root, 'US').click();
    await settle(fixture);
    expect(byTestId(root, 'linked-choice')?.textContent).toBe('Courier');
    button(root, 'NZ').click();
    await settle(fixture);
    expect(byTestId(root, 'linked-choice')?.textContent).toBe('NZ Post');
  });

  it('resource demo: loads, reloads on a new request and reports errors', async () => {
    const fixture = TestBed.createComponent(ResourceDemoComponent);
    fixture.componentRef.setInput('delayMs', 5);
    await settle(fixture, 1);
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'resource-value')?.textContent).toBe('loading…');
    await wait(20);
    await settle(fixture);
    expect(byTestId(root, 'resource-value')?.textContent).toBe('Ada Lovelace');
    expect(byTestId(root, 'resource-status')?.textContent).toBe('Resolved');

    fixture.componentInstance.id.set(9);
    await wait(20);
    await settle(fixture);
    expect(byTestId(root, 'resource-value')?.textContent).toBe('not found');
    expect(byTestId(root, 'resource-status')?.textContent).toBe('Error');
  });

  it('fetchPerson rejects when aborted', async () => {
    const controller = new AbortController();
    const pending = fetchPerson(0, 1000, controller.signal);
    controller.abort();
    await expect(pending).rejects.toThrow('aborted');
  });

  it('afterRenderEffect demo: focuses the input once it has been rendered', async () => {
    const fixture = TestBed.createComponent(AfterRenderEffectDemoComponent);
    fixture.autoDetectChanges();
    await fixture.whenStable();
    const root: HTMLElement = fixture.nativeElement;
    button(root, 'Edit').click();
    await fixture.whenStable();
    const input = byTestId<HTMLInputElement>(root, 'are-input')!;
    expect(document.activeElement).toBe(input);
    expect(text(root)).toContain('Focused 1 time(s)');
  });

  it('standalone demo: every class is standalone without saying so', async () => {
    const fixture = TestBed.createComponent(StandaloneDemoComponent);
    await settle(fixture);
    button(fixture.nativeElement, 'Run isStandalone()').click();
    await settle(fixture);
    const lines = Array.from(fixture.nativeElement.querySelectorAll('[data-testid="standalone-results"] li')).map((li) =>
      text(li as Element),
    );
    expect(lines).toEqual([
      'NoticeComponent: true',
      'MoneyPipe: true',
      'AfterRenderEffectDemoComponent: true',
      'StandaloneDemoComponent: true',
    ]);
  });
});
