/**
 * Unit tests for home.component.
 *
 * @author Animesh Kumar Dubey
 */
import { provideLocationMocks } from '@angular/common/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { HomeComponent, LESSONS } from '../../src/app/home/home.component';
import { heading } from '../support/dom';
import { APP_TITLE } from '../support/version';

describe('HomeComponent', () => {
  it('names the version and links to every lesson', () => {
    TestBed.configureTestingModule({ imports: [HomeComponent], providers: [provideRouter([]), provideLocationMocks()] });
    const fixture = TestBed.createComponent(HomeComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(heading(root)).toBe(`${APP_TITLE} tutorial`);
    const hrefs = Array.from(root.querySelectorAll('li a')).map((a) => a.getAttribute('href'));
    expect(hrefs).toEqual(LESSONS.map((l) => l.path));
    expect(hrefs).toEqual(['/todos', '/catalog', '/login', '/dashboard', '/whats-new']);
  });
});
