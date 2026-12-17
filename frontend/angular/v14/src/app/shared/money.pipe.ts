/**
 * Pure pipe that formats an amount in cents as a dollar string using the shared
 * formatter.
 *
 * @author Animesh Kumar Dubey
 */
import { Pipe, PipeTransform } from '@angular/core';

import { formatCents } from '../core/logic/money';

/**
 * `{{ 4999 | money }}` → `$49.99`. A pure pipe: Angular only re-runs it when
 * the input value changes, so it is cheaper than calling formatCents() from
 * the template on every change detection.
 *
 * `standalone: true` (Angular 14, developer preview): the pipe is not
 * declared in any NgModule. SharedModule *imports* and re-exports it for the
 * NgModule-based lessons, and standalone components import it directly.
 */
@Pipe({ name: 'money', standalone: true })
export class MoneyPipe implements PipeTransform {
  transform(cents: number): string {
    return formatCents(cents);
  }
}
