// Regression: fixtures/regression/algorithms/sorting.json `cases` via bucketSort.
// The other sorting.json keys (extra, wide-range, stability) for all 11 sorts are in
// algorithms-sorting-fixture-keys.test.js.
//
// Author: Animesh Kumar Dubey
import { describeSortingFixture } from '../helpers/fixtures.js';
import { bucketSort } from '../../algorithms/sorting/bucketsort/bucket-sort.js';

describeSortingFixture('bucketSort', bucketSort);
