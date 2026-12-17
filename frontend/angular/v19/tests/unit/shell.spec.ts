/**
 * Unit tests for shell.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { AppComponent } from '../../src/app/app.component';
import { HomeComponent, LESSONS } from '../../src/app/home/home.component';
import { heading, text } from '../helpers';

describe('AppComponent', () => {
  it('has a nav with exactly the six lesson links', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    const fixture = TestBed.createComponent(AppComponent);
    fixture.detectChanges();
    const nav = fixture.nativeElement.querySelector('nav') as HTMLElement;
    expect(Array.from(nav.querySelectorAll('a')).map((a) => [text(a), a.getAttribute('href')])).toEqual([
      ['Home', '/'],
      ['Todos', '/todos'],
      ['Catalog', '/catalog'],
      ['Sign in', '/login'],
      ['Dashboard', '/dashboard'],
      ["What's new", '/whats-new'],
    ]);
  });
});

describe('HomeComponent', () => {
  it('names the version and links every lesson', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    const fixture = TestBed.createComponent(HomeComponent);
    fixture.detectChanges();
    expect(heading(fixture.nativeElement)).toBe('Angular 19 tutorial');
    expect(fixture.nativeElement.querySelectorAll('.lessons a')).toHaveLength(LESSONS.length);
  });
});
