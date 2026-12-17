// Regression: replays fixtures/regression/datastructures/disjointset.json (args = [n]).
// The fixtures compare the ROOTS returned by find, so the exact union-by-rank rule matters.
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { DisjointSet } from '../../datastructures/disjointset/disjoint-set.js';

describeKeyedOpScripts('datastructures/disjointset.json', 'cases', (n) => new DisjointSet(n));
