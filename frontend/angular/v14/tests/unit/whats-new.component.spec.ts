/**
 * Unit tests for whats-new.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Title } from '@angular/platform-browser';

import { PageTitleDemoComponent } from '../../src/app/whats-new/demos/page-title-demo.component';
import { StandaloneDemoComponent } from '../../src/app/whats-new/demos/standalone-demo.component';
import { TypedFormsDemoComponent } from '../../src/app/whats-new/demos/typed-forms-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byLabel, byTestId, heading, textOf, typeInto } from '../support/dom';
import { APP_TITLE } from '../support/version';

describe("What's new in Angular 14", () => {
  // Standalone components are imported, not declared: no NgModule needed.
  it('renders the heading and one demo per feature', () => {
    TestBed.configureTestingModule({ imports: [WhatsNewComponent] });
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture)).toBe(`What's new in ${APP_TITLE}`);
    expect(allByTestId(fixture, 'whatsnew-demo')).toHaveLength(3);
  });

  describe('typed forms demo', () => {
    let fixture: ComponentFixture<TypedFormsDemoComponent>;
    beforeEach(() => {
      TestBed.configureTestingModule({ imports: [TypedFormsDemoComponent] });
      fixture = TestBed.createComponent(TypedFormsDemoComponent);
      fixture.detectChanges();
    });

    it('shows the typed value as the user types', () => {
      typeInto(byLabel(fixture, 'Name (FormControl<string>)'), 'Grace');
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'typed-value'))).toBe('{"name":"Grace","nickname":"ada"}');
    });

    it('says on the page what reset() really does', () => {
      expect(textOf(fixture.nativeElement)).toContain("goes back to its initial value, 'Ada'");
    });

    it('resets a non-nullable control to its initial value and a nullable one to null', () => {
      typeInto(byLabel(fixture, 'Name (FormControl<string>)'), 'Grace');
      button(fixture, 'Reset').click();
      fixture.detectChanges();
      expect(textOf(byTestId(fixture, 'typed-value'))).toBe('{"name":"Ada","nickname":null}');
    });
  });

  it('standalone demo: the imported standalone button works', () => {
    TestBed.configureTestingModule({ imports: [StandaloneDemoComponent] });
    const fixture = TestBed.createComponent(StandaloneDemoComponent);
    fixture.detectChanges();
    button(fixture, 'Like (0)').click();
    fixture.detectChanges();
    button(fixture, 'Like (1)').click();
    fixture.detectChanges();
    expect(button(fixture, 'Like (2)')).toBeTruthy();
  });

  it('page title demo: reads the title through an inject() function', () => {
    TestBed.configureTestingModule({ imports: [PageTitleDemoComponent] });
    TestBed.inject(Title).setTitle('First');
    const fixture = TestBed.createComponent(PageTitleDemoComponent);
    fixture.detectChanges();
    expect(textOf(byTestId(fixture, 'page-title'))).toBe('First');
    TestBed.inject(Title).setTitle("What's new · Angular 14 tutorial");
    button(fixture, 'Read the document title').click();
    fixture.detectChanges();
    expect(textOf(byTestId(fixture, 'page-title'))).toBe("What's new · Angular 14 tutorial");
  });
});
