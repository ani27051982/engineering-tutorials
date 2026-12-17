/**
 * Shared NgModule that declares the money pipe and re-exports it with
 * CommonModule and ReactiveFormsModule for feature modules.
 *
 * @author Animesh Kumar Dubey
 */
import { CommonModule } from '@angular/common';
import { NgModule } from '@angular/core';
import { ReactiveFormsModule } from '@angular/forms';

import { MoneyPipe } from './money.pipe';

/**
 * What every lesson's template needs: *ngIf/*ngFor and the async pipe
 * (CommonModule), reactive forms, and the money pipe.
 *
 * In an NgModule app a component can only use what its *declaring module*
 * imports, so the usual trick is one SharedModule that re-exports the common
 * pieces. Angular 14 starts replacing this with standalone components that
 * import what they use themselves.
 */
@NgModule({
  declarations: [MoneyPipe],
  imports: [CommonModule],
  exports: [CommonModule, ReactiveFormsModule, MoneyPipe],
})
export class SharedModule {}
