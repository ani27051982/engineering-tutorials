/**
 * Shared NgModule that imports the standalone money pipe and re-exports it with
 * CommonModule and ReactiveFormsModule for lesson modules.
 *
 * @author Animesh Kumar Dubey
 */
import { CommonModule } from '@angular/common';
import { NgModule } from '@angular/core';
import { ReactiveFormsModule } from '@angular/forms';

import { MoneyPipe } from './money.pipe';

/**
 * What every NgModule-based lesson's template needs: *ngIf/*ngFor and the
 * async pipe (CommonModule), reactive forms, and the money pipe.
 *
 * MoneyPipe is standalone now, so it goes in `imports` (not
 * `declarations`): this is how standalone pieces and NgModules mix.
 */
@NgModule({
  imports: [CommonModule, MoneyPipe],
  exports: [CommonModule, ReactiveFormsModule, MoneyPipe],
})
export class SharedModule {}
