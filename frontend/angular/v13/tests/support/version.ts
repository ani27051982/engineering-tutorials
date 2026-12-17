/**
 * What the pages call this app ("Angular 13"), read from e2e.json like the
 * Playwright suite does.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';

export const APP_TITLE: string = (
  JSON.parse(readFileSync(resolve(process.cwd(), 'e2e.json'), 'utf8')) as { title: string }
).title;
