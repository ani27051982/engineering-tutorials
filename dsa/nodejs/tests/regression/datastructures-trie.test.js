// Regression: replays fixtures/regression/datastructures/trie.json.
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { Trie } from '../../datastructures/trie/trie.js';

describeKeyedOpScripts('datastructures/trie.json', 'cases', () => new Trie());
