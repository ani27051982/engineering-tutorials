/**
 * Lazy NgModule for the What's new lesson that declares the Angular 13 demos,
 * including the dynamically created greeting card.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { DynamicComponentDemoComponent } from './demos/dynamic-component-demo.component';
import { GreetingCardComponent } from './demos/greeting-card.component';
import { RxjsPromiseDemoComponent } from './demos/rxjs-promise-demo.component';
import { WhatsNewComponent } from './whats-new.component';

/**
 * The What's new lesson. GreetingCardComponent is declared like any other
 * component; with Ivy it does not need an `entryComponents` entry even
 * though it is only ever created dynamically.
 */
@NgModule({
  declarations: [WhatsNewComponent, DynamicComponentDemoComponent, GreetingCardComponent, RxjsPromiseDemoComponent],
  imports: [SharedModule, RouterModule.forChild([{ path: '', component: WhatsNewComponent }])],
})
export class WhatsNewModule {}
