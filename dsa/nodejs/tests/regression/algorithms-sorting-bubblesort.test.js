// Regression: fixtures/regression/algorithms/sorting.json `cases` via bubbleSort.
// The other sorting.json keys (extra, wide-range, stability) for all 11 sorts are in
// algorithms-sorting-fixture-keys.test.js.
//
// Author: Animesh Kumar Dubey
import { describeSortingFixture } from '../helpers/fixtures.js';
import { bubbleSort } from '../../algorithms/sorting/bubblesort/bubble-sort.js';

describeSortingFixture('bubbleSort', bubbleSort);
