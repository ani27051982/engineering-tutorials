/**
 * Composite pattern: treat single objects and trees of objects the same way.
 *
 * A `File` (leaf) and a `Directory` (composite) both extend `Node`. Asking
 * for `size()`, `fileCount()`, `findByExtension()` or `listing()` works on
 * either, and a directory answers by asking its children: the recursion is
 * the pattern.
 *
 * This is the "transparent" variant: `add()` is on `Node`, so callers need no
 * `instanceof` checks, and a file refuses it at run time. `Directory#add`
 * keeps the structure a tree (no cycles, one parent per node, unique names)
 * and changes nothing when it fails.
 *
 * Children are visited in ordinal name order (plain `<` on strings compares
 * UTF-16 code units, never the locale; `localeCompare` would differ between
 * machines). Behaviour matches `fixtures/regression/composite.json`.
 *
 * @module structural/composite/file-system
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown for a blank name, a name containing "/", or a negative size. */
export class InvalidNodeError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'InvalidNodeError';
  }
}

/** Thrown when something is added to a file. */
export class NotADirectoryError extends Error {
  /** @param {string} name the file's name */
  constructor(name) {
    super(`${name} is a file and cannot have children`);
    this.name = 'NotADirectoryError';
  }
}

/** Thrown when an add would break the tree: a cycle, a second parent or a duplicate name. */
export class TreeError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'TreeError';
  }
}

/**
 * Ordinal comparison of two nodes by name.
 * @param {Node} a
 * @param {Node} b
 * @returns {number}
 */
const byName = (a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0);

/**
 * Text after the last dot, or null for a name without a dot or whose only
 * dot is the first character (".txt").
 * @param {string} name
 * @returns {string | null}
 */
function extensionOf(name) {
  const dot = name.lastIndexOf('.');
  return dot > 0 ? name.slice(dot + 1) : null;
}

/**
 * The component: what files and directories have in common.
 * @abstract
 */
export class Node {
  #name;
  #hasParent = false;

  /**
   * @param {string} name non-blank, without "/"
   * @throws {InvalidNodeError}
   */
  constructor(name) {
    if (typeof name !== 'string' || name.trim() === '' || name.includes('/')) {
      throw new InvalidNodeError(`invalid node name ${JSON.stringify(name)}: must be non-blank without "/"`);
    }
    this.#name = name;
  }

  /** @returns {string} the node's own name (not a path) */
  get name() {
    return this.#name;
  }

  /** @returns {boolean} whether the node is already inside a directory */
  hasParent() {
    return this.#hasParent;
  }

  /**
   * Called by {@link Directory#add} once every check passed.
   * @protected
   */
  markAttached() {
    this.#hasParent = true;
  }

  /** @returns {boolean} true for a directory */
  isDirectory() {
    throw new Error('not implemented');
  }

  /** @returns {number} total size in bytes */
  size() {
    throw new Error('not implemented');
  }

  /** @returns {number} files at or below this node (directories are not counted) */
  fileCount() {
    throw new Error('not implemented');
  }

  /**
   * @param {Node} node
   * @returns {boolean} whether `node` is this node or anywhere below it (identity)
   */
  contains(node) {
    return node === this;
  }

  /**
   * Adds a child (only directories accept children).
   * @param {Node} child
   */
  add(child) {
    throw new Error(`add(${child?.name}) not implemented`);
  }

  /**
   * Paths of files whose extension (text after the last dot) equals `ext`.
   * @param {string} ext extension without the dot, compared exactly
   * @returns {string[]} paths starting with this node's name, in listing order
   */
  findByExtension(ext) {
    const out = [];
    this.collect(ext, '', out);
    return out;
  }

  /** @returns {string[]} indented tree listing, two spaces per level */
  listing() {
    const out = [];
    this.appendLines(0, out);
    return out;
  }

  /**
   * Recursive step of {@link Node#findByExtension}.
   * @protected
   * @param {string} ext
   * @param {string} prefix parent path ending with "/", or ""
   * @param {string[]} out
   */
  collect(ext, prefix, out) {
    throw new Error(`collect(${ext}, ${prefix}, ${out}) not implemented`);
  }

  /**
   * Recursive step of {@link Node#listing}.
   * @protected
   * @param {number} depth
   * @param {string[]} out
   */
  appendLines(depth, out) {
    throw new Error(`appendLines(${depth}, ${out}) not implemented`);
  }
}

/** The leaf: a named file with a size in bytes. */
export class File extends Node {
  #size;

  /**
   * @param {string} name non-blank, without "/"
   * @param {number} sizeBytes integer >= 0
   * @throws {InvalidNodeError}
   */
  constructor(name, sizeBytes) {
    super(name);
    if (!Number.isInteger(sizeBytes) || sizeBytes < 0) {
      throw new InvalidNodeError(`file size must be an integer >= 0, got ${sizeBytes}`);
    }
    this.#size = sizeBytes;
  }

  /** @returns {boolean} always false */
  isDirectory() {
    return false;
  }

  /** @returns {number} the file's own size */
  size() {
    return this.#size;
  }

  /** @returns {number} always 1 */
  fileCount() {
    return 1;
  }

  /**
   * Always fails: a file cannot have children.
   * @param {Node} _child
   * @throws {NotADirectoryError}
   */
  add(_child) {
    throw new NotADirectoryError(this.name);
  }

  /** @protected @param {string} ext @param {string} prefix @param {string[]} out */
  collect(ext, prefix, out) {
    if (extensionOf(this.name) === ext) out.push(prefix + this.name);
  }

  /** @protected @param {number} depth @param {string[]} out */
  appendLines(depth, out) {
    out.push(`${'  '.repeat(depth)}${this.name} (${this.#size} B)`);
  }
}

/** The composite: a named container of files and directories. */
export class Directory extends Node {
  /** @type {Node[]} */
  #children = [];

  /**
   * @param {string} name non-blank, without "/"
   * @throws {InvalidNodeError}
   */
  constructor(name) {
    super(name);
  }

  /** @returns {Node[]} direct children sorted by name (a copy: callers cannot bypass add) */
  children() {
    return [...this.#children].sort(byName);
  }

  /** @returns {boolean} always true */
  isDirectory() {
    return true;
  }

  /** @returns {number} sum of the children's sizes; 0 when empty */
  size() {
    return this.#children.reduce((total, child) => total + child.size(), 0);
  }

  /** @returns {number} files anywhere below this directory */
  fileCount() {
    return this.#children.reduce((total, child) => total + child.fileCount(), 0);
  }

  /**
   * @param {Node} node
   * @returns {boolean} whether `node` is this directory or anywhere below it
   */
  contains(node) {
    return node === this || this.#children.some((child) => child.contains(node));
  }

  /**
   * Adds a child; a failed add changes nothing.
   * @param {Node} child
   * @throws {TreeError} if `child` is this directory or an ancestor of it (a
   *   directory cannot contain itself), already has a parent, or its name is taken
   */
  add(child) {
    if (!(child instanceof Node)) {
      throw new TypeError('only a Node can be added');
    }
    // "child contains this" covers add(this) and adding an ancestor: both
    // would close a cycle, and size() would recurse until the stack overflows.
    if (child.contains(this)) {
      throw new TreeError(`${child.name} cannot go inside ${this.name}: a directory cannot contain itself`);
    }
    if (child.hasParent()) {
      throw new TreeError(`${child.name} is already inside another directory`);
    }
    if (this.#children.some((existing) => existing.name === child.name)) {
      throw new TreeError(`${this.name} already has a child named ${child.name}`);
    }
    this.#children.push(child);
    child.markAttached();
  }

  /** @protected @param {string} ext @param {string} prefix @param {string[]} out */
  collect(ext, prefix, out) {
    const here = `${prefix}${this.name}/`;
    for (const child of this.children()) child.collect(ext, here, out);
  }

  /** @protected @param {number} depth @param {string[]} out */
  appendLines(depth, out) {
    out.push(`${'  '.repeat(depth)}${this.name}/ (${this.size()} B)`);
    for (const child of this.children()) child.appendLines(depth + 1, out);
  }
}

/**
 * Runnable demo: builds a small directory tree, then asks the root and a
 * single file the same questions (`size`, `fileCount`, `findByExtension`)
 * to show that the client treats leaves and composites alike. Ends with the
 * errors the tree guards against: adding to a file, a cycle, a second parent
 * and a duplicate name.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/composite/file-system.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Composite: a file system tree ==');
  const home = new Directory('home');
  const notes = new Directory('notes');
  const todo = new File('todo.txt', 120);
  notes.add(todo);
  notes.add(new File('ideas.md', 300));
  home.add(notes);
  home.add(new File('photo.jpg', 2048));
  home.add(new File('Makefile', 64));
  console.log('home.listing() ->');
  for (const line of home.listing()) console.log(`  ${line}`);
  // The same calls work on a directory (sum of children) and on a single file.
  console.log(`home.size() -> ${home.size()} B, home.fileCount() -> ${home.fileCount()}`);
  console.log(`todo.size() -> ${todo.size()} B, todo.fileCount() -> ${todo.fileCount()}`);
  console.log(`home.findByExtension('txt') -> [${home.findByExtension('txt').join(', ')}]`);
  // "Makefile" has no dot, so it has no extension and never matches.
  console.log(`home.findByExtension('Makefile') -> [${home.findByExtension('Makefile').join(', ')}]`);
  console.log(`empty Directory('tmp').size() -> ${new Directory('tmp').size()}`);
  const attempts = [
    ['todo.add(File)', () => todo.add(new File('x.txt', 1))],
    ['notes.add(home) (cycle)', () => notes.add(home)],
    ['new Directory("other").add(todo) (second parent)', () => new Directory('other').add(todo)],
    ['home.add(File "Makefile") (duplicate)', () => home.add(new File('Makefile', 1))],
    ['new File("a/b", 1)', () => new File('a/b', 1)],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
}

if (process.argv[1] === import.meta.filename) main();
