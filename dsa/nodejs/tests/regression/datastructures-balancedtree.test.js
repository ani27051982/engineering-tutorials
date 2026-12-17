// Regression: replays fixtures/regression/datastructures/balancedtree.json.
// The fixtures compare exact shapes (preorder / preorder_colors), and the generator made
// sure they reach every rotation and fix-up case, including the mirror images.
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { AvlTree } from '../../datastructures/balancedtree/avl-tree.js';
import { RedBlackTree } from '../../datastructures/balancedtree/red-black-tree.js';

describeKeyedOpScripts('datastructures/balancedtree.json', 'avl', () => new AvlTree());
describeKeyedOpScripts('datastructures/balancedtree.json', 'redblack', () => new RedBlackTree());
