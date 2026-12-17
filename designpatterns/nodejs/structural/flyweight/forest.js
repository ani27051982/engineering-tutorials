/**
 * Flyweight pattern: share the heavy, repeated part of many objects.
 *
 * A forest has many trees but few kinds. What every oak has in common (name,
 * color, texture: the **intrinsic** state) lives in one frozen `TreeType`.
 * Each `Tree` keeps only what is unique to it (x, y: the **extrinsic** state)
 * and a reference to its type. `TreeFactory` hands out an existing type for a
 * known combination and creates one only for a new combination.
 *
 * `Forest#memoryEstimate` puts numbers on the saving with a simple cost
 * model. Behaviour matches `fixtures/regression/flyweight.json`.
 *
 * @module structural/flyweight/forest
 *
 * @author Animesh Kumar Dubey
 */

/** Bytes for the two coordinates a tree stores (8 each). */
export const COORDINATE_BYTES = 16;
/** Bytes for a tree's reference to its shared type. */
export const REFERENCE_BYTES = 8;

/** Thrown when a tree-type field is empty or only whitespace. */
export class InvalidTreeTypeError extends Error {
  /** @param {string} field which field was blank */
  constructor(field) {
    super(`tree ${field} must not be blank`);
    this.name = 'InvalidTreeTypeError';
  }
}

/**
 * The flyweight: intrinsic state shared by every tree of one kind. Frozen,
 * because a change made through one tree would show up in all of them.
 * Get instances from {@link TreeFactory#getTreeType}, never with `new`.
 */
export class TreeType {
  /**
   * @param {string} name kind of tree
   * @param {string} color
   * @param {string} texture
   */
  constructor(name, color, texture) {
    this.name = name;
    this.color = color;
    this.texture = texture;
    Object.freeze(this);
  }

  /**
   * @param {number} x extrinsic state supplied by the caller
   * @param {number} y
   * @returns {string} e.g. "Oak [green, rough] at (1, 2)"
   */
  draw(x, y) {
    return `${this.name} [${this.color}, ${this.texture}] at (${x}, ${y})`;
  }

  /** @returns {number} size of the shared data in the cost model */
  intrinsicBytes() {
    return this.name.length + this.color.length + this.texture.length;
  }
}

/** Creates each distinct {@link TreeType} once and reuses it afterwards. */
export class TreeFactory {
  /** @type {Map<string, TreeType>} insertion-ordered, so types() is in creation order */
  #types = new Map();

  /**
   * Returns the shared type for these fields, creating it on first use.
   * @param {string} name
   * @param {string} color
   * @param {string} texture
   * @returns {TreeType}
   * @throws {InvalidTreeTypeError} for a blank field; checked before the
   *   cache is touched, so a rejected call leaves no type behind
   */
  getTreeType(name, color, texture) {
    for (const [field, value] of [['name', name], ['color', color], ['texture', texture]]) {
      if (typeof value !== 'string' || value.trim() === '') throw new InvalidTreeTypeError(field);
    }
    // JSON of an array keeps the fields apart; name + color + texture would
    // merge ("ab", "c", "d") and ("a", "bc", "d") into one key.
    const key = JSON.stringify([name, color, texture]);
    let type = this.#types.get(key);
    if (!type) {
      type = new TreeType(name, color, texture);
      this.#types.set(key, type);
    }
    return type;
  }

  /** @returns {number} how many distinct types exist */
  typeCount() {
    return this.#types.size;
  }

  /** @returns {TreeType[]} the types in creation order */
  types() {
    return [...this.#types.values()];
  }
}

/** A context object: position plus a reference to the shared type. */
export class Tree {
  /**
   * @param {number} x
   * @param {number} y
   * @param {TreeType} type the shared flyweight
   */
  constructor(x, y, type) {
    this.x = x;
    this.y = y;
    this.type = type;
    Object.freeze(this);
  }

  /** @returns {string} the shared type drawn at this tree's position */
  draw() {
    return this.type.draw(this.x, this.y);
  }
}

/**
 * @typedef {object} MemoryEstimate
 * @property {number} withFlyweight trees x (coordinates + reference) + each type once
 * @property {number} withoutFlyweight trees x (coordinates + own copy of the type data)
 * @property {number} saved withoutFlyweight - withFlyweight (negative with little sharing)
 */

/** The client: plants trees whose types come from a factory. */
export class Forest {
  #factory;
  /** @type {Tree[]} */
  #trees = [];

  /** @param {TreeFactory} [factory] a factory to share with other forests; a new one by default */
  constructor(factory = new TreeFactory()) {
    this.#factory = factory;
  }

  /** @returns {TreeFactory} the factory this forest uses */
  get factory() {
    return this.#factory;
  }

  /**
   * @param {number} x
   * @param {number} y
   * @param {string} name
   * @param {string} color
   * @param {string} texture
   * @returns {Tree} the planted tree
   * @throws {InvalidTreeTypeError} for a blank field (nothing is planted)
   */
  plantTree(x, y, name, color, texture) {
    const tree = new Tree(x, y, this.#factory.getTreeType(name, color, texture));
    this.#trees.push(tree);
    return tree;
  }

  /** @returns {number} trees planted */
  treeCount() {
    return this.#trees.length;
  }

  /** @returns {number} distinct types in the factory (every forest's, if shared) */
  typeCount() {
    return this.#factory.typeCount();
  }

  /** @returns {string[]} one line per tree, in planting order */
  draw() {
    return this.#trees.map((tree) => tree.draw());
  }

  /** @returns {MemoryEstimate} the cost model with and without sharing */
  memoryEstimate() {
    const shared = this.#factory.types().reduce((sum, t) => sum + t.intrinsicBytes(), 0);
    const withFlyweight = this.#trees.length * (COORDINATE_BYTES + REFERENCE_BYTES) + shared;
    const withoutFlyweight = this.#trees.reduce((sum, t) => sum + COORDINATE_BYTES + t.type.intrinsicBytes(), 0);
    return { withFlyweight, withoutFlyweight, saved: withoutFlyweight - withFlyweight };
  }
}

/**
 * Runnable demo: plants a thousand trees of only three kinds and shows that
 * the factory created three shared `TreeType` flyweights, that two trees of
 * the same kind point at the very same object, and how much memory the
 * sharing saves by the lesson's estimate. Ends with the blank-field error.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/flyweight/forest.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Flyweight: a forest of shared tree types ==');
  const forest = new Forest();
  const kinds = [
    ['Oak', 'green', 'rough'],
    ['Pine', 'dark green', 'needles'],
    ['Birch', 'white', 'smooth'],
  ];
  // Positions are extrinsic (stored per tree); name/color/texture are shared.
  for (let i = 0; i < 1000; i += 1) {
    const [name, color, texture] = kinds[i % kinds.length];
    forest.plantTree(i, (i * 7) % 50, name, color, texture);
  }
  console.log(`planted -> ${forest.treeCount()} trees, ${forest.typeCount()} shared types`);
  console.log(`first three draw() -> ${forest.draw().slice(0, 3).join(' | ')}`);
  const a = forest.plantTree(5000, 0, 'Oak', 'green', 'rough');
  const b = forest.plantTree(5001, 0, 'Oak', 'green', 'rough');
  console.log(`two new Oaks share one TreeType -> ${a.type === b.type}, still ${forest.typeCount()} types`);
  // Only the exact same three fields share a flyweight.
  forest.plantTree(0, 1, 'Oak', 'autumn red', 'rough');
  console.log(`an Oak in 'autumn red' -> ${forest.typeCount()} types`);
  const { withFlyweight, withoutFlyweight, saved } = forest.memoryEstimate();
  console.log(`memoryEstimate() -> with ${withFlyweight} B, without ${withoutFlyweight} B, saved ${saved} B`);
  console.log(`empty Forest().memoryEstimate() -> ${JSON.stringify(new Forest().memoryEstimate())}`);
  try {
    forest.plantTree(1, 1, 'Elm', ' ', 'rough');
  } catch (err) {
    console.log(`plantTree(..., color ' ') -> error: ${err.name}: ${err.message} (types still ${forest.typeCount()})`);
  }
}

if (process.argv[1] === import.meta.filename) main();
