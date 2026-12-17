// Regression: replays fixtures/regression/datastructures/hashtable.json.
// Both keys hold the same scripts: the two collision strategies must behave identically
// from the outside (including the capacity, because both resize on live keys only).
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { ChainingHashTable } from '../../datastructures/hashtable/chaining-hash-table.js';
import { LinearProbingHashTable } from '../../datastructures/hashtable/linear-probing-hash-table.js';

describeKeyedOpScripts('datastructures/hashtable.json', 'chaining', () => new ChainingHashTable());
describeKeyedOpScripts('datastructures/hashtable.json', 'linearprobing', () => new LinearProbingHashTable());
