import { NgModule } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { CartStore } from './cart-store.service';
import { CatalogComponent } from './catalog.component';

/**
 * The Catalog lesson. CartStore is provided here: a lazy module gets its own
 * child injector, so the cart is created when the lesson is first visited
 * and shared by everything inside it.
 */
@NgModule({
  declarations: [CatalogComponent],
  imports: [SharedModule, RouterModule.forChild([{ path: '', component: CatalogComponent }])],
  providers: [CartStore],
})
export class CatalogModule {}
