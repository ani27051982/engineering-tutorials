/**
 * Named regression: a component inside `@defer` must come from its own file.
 *
 * The compiler can only move a dependency of `@defer` into a lazy chunk by
 * turning its `import` statement into a dynamic `import()`. The prime table
 * used to be declared in the same file as the demo that defers it: there was
 * no import to turn, so the build put it into the page's chunk, the demo still
 * looked right, and nothing was loaded lazily.
 *
 * @author Animesh Kumar Dubey
 */
import { readdirSync, readFileSync } from 'fs';
import { resolve } from 'path';

const APP = resolve(process.cwd(), 'src/app');

/** Every .ts file under src/app with its text. */
function sources(): { file: string; text: string }[] {
  return (readdirSync(APP, { recursive: true }) as string[])
    .filter((file) => file.endsWith('.ts'))
    .map((file) => ({ file, text: readFileSync(resolve(APP, file), 'utf8') }));
}

describe('regression: deferred components are lazy', () => {
  const deferred = sources().flatMap(({ file, text }) =>
    [...text.matchAll(/^\s*@defer[^{]*\{\s*<(app-[\w-]+)/gm)].map((match) => ({ file, text, selector: match[1] })),
  );

  it('finds the two @defer blocks of the app', () => {
    expect(deferred.map((d) => d.selector).sort()).toEqual(['app-category-table', 'app-prime-table']);
  });

  it('declares none of them in the file that defers it', () => {
    for (const { file, text, selector } of deferred) {
      expect([file, text.includes(`selector: '${selector}'`)]).toEqual([file, false]);
    }
  });
});
