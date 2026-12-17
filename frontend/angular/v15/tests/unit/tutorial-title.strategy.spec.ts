/**
 * Unit tests for tutorial-title.strategy.
 *
 * @author Animesh Kumar Dubey
 */
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Title } from '@angular/platform-browser';
import { provideRouter, Router, TitleStrategy } from '@angular/router';

import { TITLE_SUFFIX, TutorialTitleStrategy } from '../../src/app/core/tutorial-title.strategy';

@Component({ standalone: true, template: '' })
class BlankComponent {}

describe('TutorialTitleStrategy', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([
          { path: 'titled', title: 'Todos', component: BlankComponent },
          { path: 'parent', title: 'Parent', children: [{ path: 'child', title: 'Child', component: BlankComponent }] },
          { path: 'untitled', component: BlankComponent },
        ]),
        { provide: TitleStrategy, useClass: TutorialTitleStrategy },
      ],
    });
  });

  async function titleAfter(url: string): Promise<string> {
    await TestBed.inject(Router).navigateByUrl(url);
    return TestBed.inject(Title).getTitle();
  }

  it('adds the tutorial suffix to the route title', async () => {
    expect(await titleAfter('/titled')).toBe(`Todos · ${TITLE_SUFFIX}`);
  });

  it('uses the deepest route that has a title', async () => {
    expect(await titleAfter('/parent/child')).toBe(`Child · ${TITLE_SUFFIX}`);
  });

  it('falls back to the suffix alone', async () => {
    expect(await titleAfter('/untitled')).toBe(TITLE_SUFFIX);
  });
});
