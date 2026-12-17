/**
 * Template Method pattern: one fixed export algorithm, format-specific steps
 * in subclasses.
 *
 * `DataExporter#export` is the template method. It fixes the order of the
 * steps once, for every format:
 *
 *     check rows -> open -> header hook -> formatRow per row -> footer hook -> close
 *
 * Subclasses fill in the steps: `formatRow` is the primitive operation (every
 * format must implement it); `headerLines` and `footerLines` are hooks with a
 * default of "write nothing". Every step that runs is logged in the result's
 * `steps`; a hook that returns no lines counts as skipped and is not logged.
 * Matches `fixtures/regression/templatemethod.json`.
 *
 * JavaScript has no `final`, so the constructor of `DataExporter` refuses a
 * subclass that overrides `export`: the template is the one thing a format
 * must not change.
 *
 * @module behavioral/templatemethod/data-exporter
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown for empty columns, a row of the wrong width or an unknown format. */
export class ExportError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'ExportError';
  }
}

/**
 * @typedef {object} ExportResult
 * @property {readonly string[]} lines output lines, in order
 * @property {readonly string[]} steps steps that ran: "open", "header", "row:1", ..., "footer", "close"
 */

/** Abstract exporter: owns the algorithm, leaves the format to subclasses. */
export class DataExporter {
  /** @type {readonly string[]} */
  #columns;

  /**
   * @param {string[]} columns column names, at least one
   * @throws {ExportError} for empty columns
   */
  constructor(columns) {
    if (new.target === DataExporter) {
      throw new TypeError('DataExporter is abstract; use a subclass');
    }
    if (Object.getPrototypeOf(this).export !== DataExporter.prototype.export) {
      throw new TypeError('subclasses must not override export(): it is the template method');
    }
    if (!Array.isArray(columns) || columns.length === 0) {
      throw new ExportError('at least one column is required');
    }
    this.#columns = Object.freeze([...columns]);
  }

  /** @returns {readonly string[]} the column names */
  get columns() {
    return this.#columns;
  }

  /**
   * Runs the template. Each call starts a fresh result, so an exporter can be reused.
   * @param {string[][]} rows one cell per column in every row
   * @returns {ExportResult}
   * @throws {ExportError} if a row's width differs from the number of columns.
   *   Every row is checked before "open", so a failed export writes nothing.
   */
  export(rows) {
    rows.forEach((row, i) => {
      if (row.length !== this.#columns.length) {
        throw new ExportError(`row ${i + 1} has ${row.length} cells, expected ${this.#columns.length}`);
      }
    });
    const lines = [];
    const steps = [];
    open(steps);
    const header = this.headerLines(this.#columns);
    if (header.length > 0) { // an empty hook is a skipped step
      steps.push('header');
      lines.push(...header);
    }
    rows.forEach((row, i) => {
      steps.push(`row:${i + 1}`);
      lines.push(this.formatRow(row));
    });
    const footer = this.footerLines(rows.length);
    if (footer.length > 0) {
      steps.push('footer');
      lines.push(...footer);
    }
    close(steps);
    return Object.freeze({ lines: Object.freeze(lines), steps: Object.freeze(steps) });
  }

  /**
   * Hook: lines written before the rows. Default: none (step skipped).
   * @param {readonly string[]} columns
   * @returns {string[]}
   */
  headerLines(columns) { // eslint-disable-line no-unused-vars
    return [];
  }

  /**
   * Hook: lines written after the rows. Default: none (step skipped).
   * @param {number} rowCount
   * @returns {string[]}
   */
  footerLines(rowCount) { // eslint-disable-line no-unused-vars
    return [];
  }

  /**
   * Primitive operation: one row as one output line.
   * @abstract
   * @param {string[]} row
   * @returns {string}
   */
  formatRow(row) {
    throw new Error(`formatRow not implemented (${row.length} cells)`);
  }
}

// Fixed steps, outside the class so no subclass can override them. A real
// exporter would open and close a file or stream here.
function open(steps) {
  steps.push('open');
}

function close(steps) {
  steps.push('close');
}

/**
 * Quotes a value the RFC 4180 way when it contains `,`, `"`, CR or LF; quotes
 * inside are doubled: `say "hi"` -> `"say ""hi"""`.
 * @param {string} value
 * @returns {string}
 */
export function csvField(value) {
  return /[",\r\n]/.test(value) ? `"${value.replaceAll('"', '""')}"` : value;
}

/** Comma-separated values with an optional header line and no footer. */
export class CsvExporter extends DataExporter {
  /**
   * @param {string[]} columns
   * @param {{includeHeader?: boolean}} [options] includeHeader false skips the header hook
   */
  constructor(columns, { includeHeader = true } = {}) {
    super(columns);
    this.includeHeader = includeHeader;
  }

  /** @inheritdoc */
  headerLines(columns) {
    return this.includeHeader ? [this.formatRow(columns)] : [];
  }

  /** @inheritdoc */
  formatRow(row) {
    return row.map(csvField).join(',');
  }
}

/**
 * Escapes a Markdown table cell: `|` -> `\|`, line break -> `<br>`.
 * @param {string} value
 * @returns {string}
 */
export function markdownCell(value) {
  return value.replaceAll('|', '\\|').replaceAll('\n', '<br>');
}

/** A GitHub-style Markdown table with a separator line and a row-count footer. */
export class MarkdownTableExporter extends DataExporter {
  /** @inheritdoc */
  headerLines(columns) {
    return [line(columns), `| ${columns.map(() => '---').join(' | ')} |`];
  }

  /** @inheritdoc */
  formatRow(row) {
    return line(row);
  }

  /**
   * A blank line, then `_N rows_` (`_1 row_` for one). The blank line ends the
   * table: in GitHub Markdown a text line right under a table is one more row.
   * @param {number} rowCount
   * @returns {string[]}
   */
  footerLines(rowCount) {
    return ['', `_${rowCount} ${rowCount === 1 ? 'row' : 'rows'}_`];
  }
}

function line(cells) {
  return `| ${cells.map(markdownCell).join(' | ')} |`;
}

/**
 * Creates an exporter by format name.
 * @param {"csv" | "csv_no_header" | "markdown"} format
 * @param {string[]} columns
 * @returns {DataExporter}
 * @throws {ExportError} for an unknown format or empty columns
 */
export function createExporter(format, columns) {
  switch (format) {
    case 'csv':
      return new CsvExporter(columns);
    case 'csv_no_header':
      return new CsvExporter(columns, { includeHeader: false });
    case 'markdown':
      return new MarkdownTableExporter(columns);
    default:
      throw new ExportError(`unknown export format: ${format}`);
  }
}

/**
 * Runnable demo: exports the same rows with each format from
 * `createExporter`. The fixed skeleton in `export()` (open, header, rows,
 * footer, close) is the same every time; only the hook methods differ, which
 * the printed `steps` make visible. Also shows CSV quoting, Markdown
 * escaping, an empty export, and the errors for a short row and an unknown
 * format.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/templatemethod/data-exporter.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Template Method: CSV and Markdown exporters ==');
  const columns = ['name', 'note'];
  const rows = [
    ['Smith, Ann', 'said "hi"'],
    ['Bo', 'a|b'],
  ];
  for (const format of ['csv', 'csv_no_header', 'markdown']) {
    const { lines, steps } = createExporter(format, columns).export(rows);
    console.log(`${format} steps -> [${steps.join(', ')}]`);
    for (const text of lines) console.log(`  ${text}`);
  }
  // No rows still runs the skeleton; the Markdown footer reports "0 rows".
  const empty = new MarkdownTableExporter(['id']).export([]);
  console.log(`markdown with no rows -> steps [${empty.steps.join(', ')}], last line "${empty.lines.at(-1)}"`);
  try {
    new CsvExporter(columns).export([['only one cell']]);
  } catch (err) {
    console.log(`export([['only one cell']]) -> error: ${err.name}: ${err.message}`);
  }
  try {
    createExporter('xml', columns);
  } catch (err) {
    console.log(`createExporter('xml') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
