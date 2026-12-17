/**
 * Lazy catalog route array that shows the catalog page and provides the cart
 * store at route level.
 *
 * @author Animesh Kumar Dubey
 */
import { Routes } from '@angular/router';

import { CartStore } from './cart-store.service';
import { CatalogComponent } from './catalog.component';

/**
 * The catalog lesson's routes, loaded lazily by `loadChildren` in
 * app.routes.ts. `providers` on a route (Angular 14+) creates an environment
 * injector for this part of the app: what CatalogModule's `providers` did
 * before standalone.
 */
export const CATALOG_ROUTES: Routes = [
  { path: '', title: 'Catalog', component: CatalogComponent, providers: [CartStore] },
];
