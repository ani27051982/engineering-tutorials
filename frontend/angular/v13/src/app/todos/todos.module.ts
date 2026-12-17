/**
 * Lazy feature NgModule for the todos lesson that declares the todo page on its
 * empty child route.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { TodosComponent } from './todos.component';

/**
 * The Todos lesson as a lazy feature module. Its single child route has an
 * empty path because the parent route in AppRoutingModule already matched
 * `todos`.
 */
@NgModule({
  declarations: [TodosComponent],
  imports: [SharedModule, RouterModule.forChild([{ path: '', component: TodosComponent }])],
})
export class TodosModule {}
