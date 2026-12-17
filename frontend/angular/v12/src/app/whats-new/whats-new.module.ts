/**
 * Lazy NgModule for the What's new lesson that declares the Angular 12 demo
 * components and imports FormsModule for them.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { HttpContextDemoComponent } from './demos/http-context-demo.component';
import { MinMaxDemoComponent } from './demos/min-max-demo.component';
import { NullishDemoComponent } from './demos/nullish-demo.component';
import { WhatsNewComponent } from './whats-new.component';

/**
 * The What's new lesson. Every demo component must be declared here before
 * WhatsNewComponent's template can use its selector. FormsModule (template-
 * driven forms) is only needed by the min/max demo, so only this module
 * imports it.
 */
@NgModule({
  declarations: [WhatsNewComponent, NullishDemoComponent, MinMaxDemoComponent, HttpContextDemoComponent],
  imports: [SharedModule, FormsModule, RouterModule.forChild([{ path: '', component: WhatsNewComponent }])],
})
export class WhatsNewModule {}
