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

/**
 * Runnable demo: clones a template document, edits the clone deeply (tags,
 * a section's paragraphs, metadata) and shows that the original is
 * untouched. Then stores templates in a `PrototypeRegistry`, creates fresh
 * copies by name and shows the error for an unknown name.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node creational/prototype/document-prototype.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Prototype: Document clones and a registry ==');
  const template = new Document({ title: 'Weekly report', tags: ['draft'], metadata: { owner: 'team-a' } });
  template.addSection('Summary');
  template.addSection('Risks', ['none yet']);
  const show = (doc) =>
    `${doc.title} tags=[${doc.tags.join(', ')}] owner=${doc.metadata.owner} ` +
    doc.sections.map((s) => `${s.heading}:${JSON.stringify(s.paragraphs)}`).join(' ');
  console.log(`template -> ${show(template)}`);
  const copy = template.clone();
  copy.title = 'Week 51';
  copy.tags.push('final');
  copy.sections[0].paragraphs.push('Shipped v2');
  copy.metadata.owner = 'team-b';
  console.log(`edited clone -> ${show(copy)}`);
  // A deep clone means nested arrays and objects are not shared.
  console.log(`template after editing the clone -> ${show(template)}`);

  const registry = new PrototypeRegistry();
  registry.register('weekly', template);
  registry.register('incident', new Document({ title: 'Incident', tags: ['sev2'] }));
  // register() keeps its own copy, so later edits to `template` do not leak in.
  template.tags.push('changed-after-register');
  console.log(`registry.names() -> [${registry.names().join(', ')}]`);
  const fresh = registry.create('weekly');
  console.log(`create('weekly') -> ${show(fresh)}`);
  console.log(`create('weekly') twice -> different objects: ${registry.create('weekly') !== fresh}`);
  try {
    registry.create('monthly');
  } catch (err) {
    console.log(`create('monthly') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
