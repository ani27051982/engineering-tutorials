// Regression: replays every operation script in fixtures/regression/datastructures/binarysearchtree.json.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
//
// Author: Animesh Kumar Dubey
import { describeOpScriptFixture } from '../helpers/fixtures.js';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';

describeOpScriptFixture('datastructures/binarysearchtree.json', () => new BinarySearchTree());
