/**
 * Prototype pattern: make new objects by deep-copying a configured example.
 *
 * Useful when building an object from scratch is expensive or fiddly (many
 * defaults, nested sections) and most new objects are "like that one, but...".
 *
 * The trap is the *shallow* copy: `{ ...doc }` copies the top level only, so
 * the clone and the original would share the same `tags` array and
 * `sections` objects. `clone()` below copies every nested level.
 *
 * Node also has the built-in `structuredClone()`, which deep-copies plain
 * data but returns plain objects, losing the class (and its methods). Writing
 * `clone()` by hand keeps the result a real `Document`.
 *
 * @module creational/prototype/document-prototype
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when a prototype name is not registered. */
export class UnknownPrototypeError extends Error {
  /** @param {string} name the missing prototype name */
  constructor(name) {
    super(`unknown prototype: ${name}`);
    this.name = 'UnknownPrototypeError';
  }
}

/**
 * @typedef {object} Section
 * @property {string} heading
 * @property {string[]} paragraphs
 */

/** A document with nested, mutable data. */
export class Document {
  /**
   * @param {object} [init]
   * @param {string} [init.title]
   * @param {string[]} [init.tags]
   * @param {Section[]} [init.sections]
   * @param {Record<string, string>} [init.metadata]
   */
  constructor({ title = 'Untitled', tags = [], sections = [], metadata = {} } = {}) {
    this.title = title;
    this.tags = tags;
    this.sections = sections;
    this.metadata = metadata;
  }

  /**
   * Adds a section and returns it so paragraphs can be pushed onto it.
   * @param {string} heading
   * @param {string[]} [paragraphs]
   * @returns {Section}
   */
  addSection(heading, paragraphs = []) {
    const section = { heading, paragraphs: [...paragraphs] };
    this.sections.push(section);
    return section;
  }

  /**
   * Deep copy. Every array and object reachable from this document is new,
   * so mutating the clone can never change the original (and vice versa).
   * O(total size of the document).
   * @returns {Document}
   */
  clone() {
    return new Document({
      title: this.title,
      tags: [...this.tags],
      sections: this.sections.map((s) => ({ heading: s.heading, paragraphs: [...s.paragraphs] })),
      metadata: { ...this.metadata },
    });
  }
}

/**
 * Keeps named, pre-configured prototypes and hands out fresh clones.
 */
export class PrototypeRegistry {
  /** @type {Map<string, Document>} */
  #prototypes = new Map();

  /**
   * Stores a prototype. The registry keeps its own copy, so later changes to
   * the object you passed in do not change what `create` returns.
   * @param {string} name
   * @param {Document} prototype
   */
  register(name, prototype) {
    this.#prototypes.set(name, prototype.clone());
  }

  /**
   * Returns a new deep copy of the named prototype.
   * @param {string} name
   * @returns {Document}
   * @throws {UnknownPrototypeError}
   */
  create(name) {
    const prototype = this.#prototypes.get(name);
    if (!prototype) {
      throw new UnknownPrototypeError(name);
    }
    return prototype.clone();
  }

  /** @returns {string[]} registered names, sorted */
  names() {
    return [...this.#prototypes.keys()].sort();
  }
}
