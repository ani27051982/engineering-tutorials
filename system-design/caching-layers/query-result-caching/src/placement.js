/**
 * Which cache node keeps which result, when one node is not enough.
 *
 * Hashing the whole query key spreads entries evenly but scatters the
 * queries of one category over every node, so every change must be matched
 * on every node. Hashing the category keeps them together, so a change goes
 * to the nodes that own its old and new category and to the node that owns the
 * queries without a category. The price is a hot node for a hot category.
 *
 * Rendezvous hashing picks the owner: the node with the highest hash of
 * (node, key). Removing a node moves only that node's keys.
 * @module placement
 *
 * @author Animesh Kumar Dubey
 */

import { ANY } from './query.js';

/** FNV-1a with a murmur3 finaliser: small, seedless, the same everywhere. */
export function hash32(text) {
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) h = Math.imul(h ^ text.charCodeAt(i), 0x01000193);
  h = Math.imul(h ^ (h >>> 16), 0x85ebca6b);
  h = Math.imul(h ^ (h >>> 13), 0xc2b2ae35);
  return (h ^ (h >>> 16)) >>> 0;
}

/** Places queries on nodes and says which nodes must see a change. */
export class Placement {
  /** @param {{nodes: string[], by: 'query'|'category'}} o */
  constructor({ nodes, by }) {
    Object.assign(this, { nodes, by });
  }

  #owner(text) {
    let best = this.nodes[0];
    for (const n of this.nodes) if (hash32(`${n}/${text}`) > hash32(`${best}/${text}`)) best = n;
    return best;
  }

  /** @param {import('./query.js').Query} q @returns {string} the node that keeps this result */
  nodeFor(q) {
    return this.#owner(this.by === 'query' ? q.key : q.category ?? ANY);
  }

  /** @param {import('./table.js').Change} change @returns {string[]} the nodes that may hold a result it alters */
  nodesForChange(change) {
    if (this.by === 'query') return this.nodes;
    const groups = [ANY, change.old?.category, change.new?.category].filter((g) => g !== undefined);
    return [...new Set(groups.map((g) => this.#owner(g)))];
  }
}
