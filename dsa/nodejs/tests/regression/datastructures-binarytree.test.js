// Regression: replays fixtures/regression/datastructures/binarytree.json.
// "cases" are operation scripts (args = [level_order]); "from_level_order" checks that
// building from a level-order list and serialising back gives the canonical form (or "error").
//
// Author: Animesh Kumar Dubey
import { describeFunctionCases, describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { BinaryTree } from '../../datastructures/binarytree/binary-tree.js';

describeKeyedOpScripts('datastructures/binarytree.json', 'cases', (levelOrder) => new BinaryTree(levelOrder));
describeFunctionCases('datastructures/binarytree.json', 'from_level_order', ({ level_order: levelOrder }) =>
  new BinaryTree(levelOrder).toLevelOrder());
