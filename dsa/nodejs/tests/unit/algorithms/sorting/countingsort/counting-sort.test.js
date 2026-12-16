// Unit tests for algorithms/sorting/countingsort.
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { countingSort } from '../../../../../algorithms/sorting/countingsort/counting-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('countingSort', countingSort);

it('countingSort rejects non-integers', () => {
  assert.throws(() => countingSort([1, 2.5]), TypeError);
});
