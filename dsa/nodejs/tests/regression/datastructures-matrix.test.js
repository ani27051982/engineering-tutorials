// Regression: replays fixtures/regression/datastructures/matrix.json (function cases).
// Every input goes through Matrix.fromRows, so an invalid matrix ([[]], ragged rows)
// yields "error" for every operation, as the contract requires.
//
// Author: Animesh Kumar Dubey
import { describeFunctionCases } from './support/datastructures-ds-fixtures.js';
import { Matrix } from '../../datastructures/matrix/matrix.js';

const FILE = 'datastructures/matrix.json';
const M = Matrix.fromRows;

describeFunctionCases(FILE, 'add', ({ a, b }) => M(a).add(M(b)).toRows());
describeFunctionCases(FILE, 'multiply', ({ a, b }) => M(a).multiply(M(b)).toRows());
describeFunctionCases(FILE, 'transpose', ({ a }) => M(a).transpose().toRows());
describeFunctionCases(FILE, 'rotate_clockwise', ({ a }) => M(a).rotateClockwise().toRows());
describeFunctionCases(FILE, 'spiral_order', ({ a }) => M(a).spiralOrder());
describeFunctionCases(FILE, 'search_sorted', ({ a, target }) => M(a).searchSorted(target));
