/**
 * Small DOM helpers shared by the unit and integration tests. They find
 * elements the way a user (and the Playwright suite) would: by data-testid,
 * by label text, or by a button's accessible name.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture } from '@angular/core/testing';

type Root = ComponentFixture<unknown> | HTMLElement;

function rootElement(root: Root): HTMLElement {
  return root instanceof HTMLElement ? root : (root.nativeElement as HTMLElement);
}

/** Every element with this data-testid. */
export function allByTestId(root: Root, id: string): HTMLElement[] {
  return Array.from(rootElement(root).querySelectorAll<HTMLElement>(`[data-testid="${id}"]`));
}

/** The first element with this data-testid, or null. */
export function byTestId(root: Root, id: string): HTMLElement | null {
  return rootElement(root).querySelector<HTMLElement>(`[data-testid="${id}"]`);
}

/** The trimmed text of an element, with runs of whitespace collapsed. */
export function textOf(el: Element | null): string {
  return (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
}

/** The texts of every element with this data-testid. */
export function textsByTestId(root: Root, id: string): string[] {
  return allByTestId(root, id).map(textOf);
}

/** A button's accessible name: aria-label if present, else its text. */
export function accessibleName(el: Element): string {
  return el.getAttribute('aria-label') ?? textOf(el);
}

/** The button whose accessible name is exactly `name`; throws if there is none. */
export function button(root: Root, name: string): HTMLButtonElement {
  const found = Array.from(rootElement(root).querySelectorAll('button')).find((b) => accessibleName(b) === name);
  if (!found) throw new Error(`No button named "${name}"`);
  return found;
}

/** The form control whose <label> reads exactly `label`. */
export function byLabel<T extends HTMLElement = HTMLInputElement>(root: Root, label: string): T {
  const el = rootElement(root);
  const labelEl = Array.from(el.querySelectorAll('label')).find((l) => textOf(l) === label);
  const control = labelEl?.htmlFor ? el.querySelector<T>(`#${labelEl.htmlFor}`) : null;
  if (!control) throw new Error(`No control labelled "${label}"`);
  return control;
}

/** Every element with role="alert". */
export function alerts(root: Root): HTMLElement[] {
  return Array.from(rootElement(root).querySelectorAll<HTMLElement>('[role="alert"]'));
}

/** The text of the page's <h1>. */
export function heading(root: Root): string {
  return textOf(rootElement(root).querySelector('h1'));
}

/** Types into an input the way a browser does: set the value, fire `input`. */
export function typeInto(input: HTMLInputElement, value: string): void {
  input.value = value;
  input.dispatchEvent(new Event('input'));
}

/** Picks an option in a <select>: set the value, fire `change`. */
export function choose(select: HTMLSelectElement, value: string): void {
  select.value = value;
  select.dispatchEvent(new Event('change'));
}

/**
 * Submits a form as pressing Enter in one of its fields would. jsdom does
 * not implement the browser's implicit submission on Enter, so the test
 * fires the resulting `submit` event itself.
 */
export function pressEnterIn(input: HTMLInputElement): void {
  input.form?.dispatchEvent(new Event('submit', { cancelable: true }));
}
