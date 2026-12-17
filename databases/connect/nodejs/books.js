// Shared sample data for the Node.js connect lessons: the Book class and four books.
//
// Every lesson (postgresql.js, mysql.js, ...) inserts these rows into its own namespace, so the
// six walkthroughs can be compared line by line. Not a lesson by itself: nothing to run here.
//
// Why prices are strings: JavaScript has one number type, a 64-bit float, which cannot hold 39.99
// exactly. pg and mysql2 therefore return NUMERIC / DECIMAL columns as strings; keep money as a
// string (or integer cents) and only turn it into a number for display maths.
//
// Author: Animesh Kumar Dubey

/** One row of `books`, built from a driver row: the same role as a Python dataclass. */
export class Book {
  constructor({ isbn, title, author, year, price, id = null }) {
    this.isbn = isbn;
    this.title = title;
    this.author = author;
    this.year = Number(year); // some drivers return integers as strings (bigint) or Decimal128
    this.price = String(price);
    this.id = id === null ? null : Number(id);
    Object.freeze(this);
  }

  /** Lower-case keys: Oracle returns ISBN, TITLE, ... so every lesson can share one mapper. */
  static fromRow(row) {
    const lower = Object.fromEntries(Object.entries(row).map(([k, v]) => [k.toLowerCase(), v]));
    return new Book(lower);
  }

  toString() {
    return `Book(isbn='${this.isbn}', title='${this.title}', author='${this.author}', year=${this.year}, price='${this.price}', id=${this.id})`;
  }
}

export const BOOKS = [
  new Book({ isbn: '9780134685991', title: 'Effective Java', author: 'Joshua Bloch', year: 2018, price: '45.00' }),
  new Book({ isbn: '9781449373320', title: 'Designing Data-Intensive Applications', author: 'Martin Kleppmann', year: 2017, price: '39.99' }),
  new Book({ isbn: '9780321842688', title: "Hacker's Delight", author: 'Henry S. Warren', year: 2012, price: '49.99' }),
  new Book({ isbn: '9781492056355', title: 'Fluent Python', author: 'Luciano Ramalho', year: 2022, price: '59.99' }),
];

export const REFACTORING = new Book({ isbn: '9780134757599', title: 'Refactoring', author: 'Martin Fowler', year: 2018, price: '47.99' });
export const CLEAN_CODE = new Book({ isbn: '9780132350884', title: 'Clean Code', author: 'Robert C. Martin', year: 2008, price: '37.49' });

/** What an attacker types into a "title" search box. */
export const INJECTION = "x' OR '1'='1";

export const describe = (b) => `${b.id === null ? '' : `#${b.id} `}${b.title} by ${b.author} (${b.year}) ${b.price}`;

/** demo(out) prints through out.write, so tests can capture it and main() can pass process.stdout. */
export const printer = (out) => (line = '') => out.write(`${line}\n`);

/** A writable that collects text, for tests. */
export function collector() {
  const parts = [];
  return { write: (s) => { parts.push(s); return true; }, text: () => parts.join('') };
}

/** Password masked, for log lines (never log a real password). */
export const maskPassword = (url) => url.replace(/\/\/([^:/@]*):[^@]*@/, '//$1:***@');
