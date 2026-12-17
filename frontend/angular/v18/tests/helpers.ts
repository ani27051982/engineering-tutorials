/**
 * Small DOM helpers shared by the unit and integration tests. They query the
 * same things the Playwright suite does (test ids, button names, labels) so
 * the jsdom tests exercise the real contract.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';
import { ComponentFixture } from '@angular/core/testing';

import { Order } from '../src/app/core/logic/dashboard';
import { Product } from '../src/app/core/logic/catalog';

/** The demo data the app serves, read from public/api (generated, same as production). */
export function demoProducts(): Product[] {
  return JSON.parse(readFileSync(resolve(__dirname, '../public/api/products.json'), 'utf8')) as Product[];
}

/** The demo orders from public/api. */
export function demoOrders(): Order[] {
  return JSON.parse(readFileSync(resolve(__dirname, '../public/api/orders.json'), 'utf8')) as Order[];
}

/** Text with runs of whitespace collapsed, like an accessible name. */
export function text(el: Element | null | undefined): string {
  return (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
}

/** The one element with this data-testid, or null. */
export function byTestId<T extends Element = HTMLElement>(root: ParentNode, id: string): T | null {
  return root.querySelector<T>(`[data-testid="${id}"]`);
}

/** Every element with this data-testid. */
export function allByTestId<T extends Element = HTMLElement>(root: ParentNode, id: string): T[] {
  return Array.from(root.querySelectorAll<T>(`[data-testid="${id}"]`));
}

/** The texts of every element with this data-testid. */
export function textsByTestId(root: ParentNode, id: string): string[] {
  return allByTestId(root, id).map((el) => text(el));
}

/** The button whose text is exactly `name` (after collapsing whitespace). */
export function button(root: ParentNode, name: string): HTMLButtonElement {
  const found = Array.from(root.querySelectorAll('button')).find((b) => text(b) === name);
  if (!found) throw new Error(`No button named "${name}"`);
  return found;
}

/** The link whose text is exactly `name`. */
export function link(root: ParentNode, name: string): HTMLAnchorElement {
  const found = Array.from(root.querySelectorAll('a')).find((a) => text(a) === name);
  if (!found) throw new Error(`No link named "${name}"`);
  return found;
}

/** The form control labelled `label`, via <label for> or a wrapping <label>. */
export function byLabel<T extends HTMLElement = HTMLInputElement>(root: ParentNode, label: string): T {
  for (const l of Array.from(root.querySelectorAll('label'))) {
    if (!text(l).startsWith(label)) continue;
    const target = l.htmlFor ? (root as Document | Element).querySelector(`#${l.htmlFor}`) : l.querySelector('input, select, textarea');
    if (target) return target as T;
  }
  throw new Error(`No control labelled "${label}"`);
}

/** Types into an input the way a user does: set the value, fire `input`. */
export function typeInto(input: HTMLInputElement, value: string): void {
  input.value = value;
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

/** Picks an option in a <select> and fires `change`. */
export function choose(select: HTMLSelectElement, value: string): void {
  select.value = value;
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

/** Submits a form the way pressing Enter in one of its inputs does. */
export function submit(form: HTMLFormElement): void {
  form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
}

/** The page's <h1>. */
export function heading(root: ParentNode): string {
  return text(root.querySelector('h1'));
}

/**
 * Lets the zoneless scheduler and pending promises (lazy routes, @defer,
 * navigation) run, rendering after each round.
 *
 * Not fixture.whenStable(): without zone.js it waits for Angular's pending
 * tasks, and an unanswered HttpClient request is one, so it would wait for a
 * request that the test has not flushed yet.
 */
export async function settle(fixture: ComponentFixture<unknown>, rounds = 4): Promise<void> {
  for (let i = 0; i < rounds; i++) {
    await new Promise((resolve) => setTimeout(resolve, 0));
    fixture.detectChanges();
  }
}
