/**
 * Shortest path category barrel. A new lesson adds ONE line here.
 * `UNREACHABLE` (-1) is the shared "no path" distance from graphutil (Dijkstra);
 * Bellman-Ford and Floyd-Warshall use `null` because -1 can be a real distance there.
 * @module algorithms/shortestpath
 *
 * @author Animesh Kumar Dubey
 */
export { UNREACHABLE } from '../graphutil/adjacency.js';
export * from './dijkstra/index.js';
export * from './bellmanford/index.js';
export * from './floydwarshall/index.js';
export * from './astar/index.js';
