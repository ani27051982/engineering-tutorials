// Unit tests: behavioral/templatemethod
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  DataExporter,
  CsvExporter,
  MarkdownTableExporter,
  ExportError,
  createExporter,
  csvField,
  markdownCell,
} from '../../behavioral/templatemethod/data-exporter.js';

test('csv writes the header, then the rows, in template order', () => {
  const result = new CsvExporter(['sku', 'qty']).export([['A1', '3'], ['B2', '10']]);
  assert.deepEqual(result.lines, ['sku,qty', 'A1,3', 'B2,10']);
  assert.deepEqual(result.steps, ['open', 'header', 'row:1', 'row:2', 'close']);
});

test('csv without header skips the hook step', () => {
  const result = new CsvExporter(['a'], { includeHeader: false }).export([['1']]);
  assert.deepEqual(result.lines, ['1']);
  assert.deepEqual(result.steps, ['open', 'row:1', 'close']);
});

test('csv field quoting (RFC 4180)', () => {
  assert.equal(csvField('plain'), 'plain');
  assert.equal(csvField(''), '');
  assert.equal(csvField(' padded '), ' padded ');
  assert.equal(csvField('a,b'), '"a,b"');
  assert.equal(csvField('say "hi"'), '"say ""hi"""');
  assert.equal(csvField('two\nlines'), '"two\nlines"');
  assert.equal(csvField('cr\rhere'), '"cr\rhere"');
});

test('csv header is quoted like a row', () => {
  assert.deepEqual(new CsvExporter(['last, first']).export([]).lines, ['"last, first"']);
});

test('markdown writes header, separator, rows and footer', () => {
  const result = new MarkdownTableExporter(['item', 'price']).export([['Pen', '150'], ['Ink', '99']]);
  assert.deepEqual(result.lines, ['| item | price |', '| --- | --- |', '| Pen | 150 |', '| Ink | 99 |', '', '_2 rows_']);
  assert.deepEqual(result.steps, ['open', 'header', 'row:1', 'row:2', 'footer', 'close']);
});

test('markdown footer is singular for one row and plural for zero', () => {
  assert.equal(new MarkdownTableExporter(['x']).export([['1']]).lines.at(-1), '_1 row_');
  assert.equal(new MarkdownTableExporter(['x']).export([]).lines.at(-1), '_0 rows_');
});

test('markdown cell escapes pipe and line break', () => {
  assert.equal(markdownCell('a|b\nc'), 'a\\|b<br>c');
});

test('an exporter can be reused and each export starts fresh', () => {
  const exporter = new CsvExporter(['a']);
  assert.deepEqual(exporter.export([['1'], ['2']]).lines, ['a', '1', '2']);
  const second = exporter.export([['3']]);
  assert.deepEqual(second.lines, ['a', '3']);
  assert.deepEqual(second.steps, ['open', 'header', 'row:1', 'close']);
  assert.ok(Object.isFrozen(second.lines));
});

test('row width mismatch throws and names the row', () => {
  assert.throws(() => new CsvExporter(['a', 'b']).export([['1', '2'], ['3']]), (err) => {
    assert.ok(err instanceof ExportError);
    assert.match(err.message, /row 2/);
    return true;
  });
});

test('empty columns and unknown format are errors', () => {
  assert.throws(() => new CsvExporter([]), ExportError);
  assert.throws(() => createExporter('xml', ['a']), ExportError);
});

test('factory maps format names', () => {
  assert.ok(createExporter('csv', ['a']) instanceof CsvExporter);
  assert.deepEqual(createExporter('csv_no_header', ['a']).export([['1']]).lines, ['1']);
  assert.ok(createExporter('markdown', ['a']) instanceof MarkdownTableExporter);
});

test('a new format only fills in the steps', () => {
  class TsvExporter extends DataExporter {
    formatRow(row) {
      return row.join('\t');
    }
  }
  const result = new TsvExporter(['a', 'b']).export([['1', '2']]);
  assert.deepEqual(result.lines, ['1\t2']); // default hooks: no header, no footer
  assert.deepEqual(result.steps, ['open', 'row:1', 'close']);
});

test('the base class is abstract and the template cannot be overridden', () => {
  assert.throws(() => new DataExporter(['a']), TypeError);
  class Rogue extends CsvExporter {
    export() {
      return { lines: [], steps: [] };
    }
  }
  assert.throws(() => new Rogue(['a']), TypeError);
});
