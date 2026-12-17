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
 * its input changes, which is cheaper than calling a method in the template.
 */
@Pipe({ name: 'money', standalone: true })
export class MoneyPipe implements PipeTransform {
  transform(cents: number): string {
    return formatCents(cents);
  }
}
