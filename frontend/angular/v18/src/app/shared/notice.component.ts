/**
 * Small muted notice component whose ng-content shows default text when the
 * parent projects nothing.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';

/**
 * A muted note. Angular 18 lets `<ng-content>` hold default content: it is
 * shown when the parent projects nothing, so `<app-notice />` alone says
 * "Nothing here yet." and `<app-notice>Done!</app-notice>` says "Done!".
 */
@Component({
  selector: 'app-notice',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="muted"><ng-content>Nothing here yet.</ng-content></span>`,
})
export class NoticeComponent {}
