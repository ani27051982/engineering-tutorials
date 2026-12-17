// Regression: fixtures/regression/algorithms/sorting.json `cases` via selectionSort.
// The other sorting.json keys (extra, wide-range, stability) for all 11 sorts are in
// algorithms-sorting-fixture-keys.test.js.
//
// Author: Animesh Kumar Dubey
import { describeSortingFixture } from '../helpers/fixtures.js';
import { selectionSort } from '../../algorithms/sorting/selectionsort/selection-sort.js';

describeSortingFixture('selectionSort', selectionSort);
