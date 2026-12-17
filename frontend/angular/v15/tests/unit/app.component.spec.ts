/**
 * Unit tests for app.component.
 *
 * @author Animesh Kumar Dubey
 */
import { provideLocationMocks } from '@angular/common/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';

import { AppComponent } from '../../src/app/app.component';
import { textOf } from '../support/dom';

@Component({ standalone: true, template: '' })
class BlankComponent {}

describe('AppComponent', () => {
  it('marks the active link with a class and aria-current="page"', async () => {
    TestBed.configureTestingModule({
      imports: [AppComponent],
      providers: [
        provideRouter([{ path: 'todos', component: BlankComponent }, { path: '', component: BlankComponent }]),
        // A fake Location (what RouterTestingModule used to set up): no real history changes in jsdom.
        provideLocationMocks(),
      ],
    });
    const fixture = TestBed.createComponent(AppComponent);
    await fixture.ngZone!.run(() => TestBed.inject(Router).navigateByUrl('/todos'));
    fixture.detectChanges();
    // RouterLinkActive applies its classes in a microtask after the view is checked.
    await fixture.whenStable();
    fixture.detectChanges();
    const links = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('nav a'));
    const todos = links.find((a) => textOf(a) === 'Todos')!;
    const home = links.find((a) => textOf(a) === 'Home')!;
    expect(todos.classList).toContain('active');
    expect(todos.getAttribute('aria-current')).toBe('page');
    expect(home.hasAttribute('aria-current')).toBe(false);
  });
});
