// Regression: fixtures/regression/algorithms/sorting.json against every EXISTING sort.
// A new sort does not edit this table: it adds its own regression file that calls
// describeSortingFixture('<name>', <sort>) from ../helpers/fixtures.js.
//
// Author: Animesh Kumar Dubey
import { describeSortingFixture } from '../helpers/fixtures.js';
import { insertionSort } from '../../algorithms/sorting/insertionsort/insertion-sort.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { quickSort } from '../../algorithms/sorting/quicksort/quick-sort.js';
import { heapSort } from '../../algorithms/sorting/heapsort/heap-sort.js';
import { countingSort } from '../../algorithms/sorting/countingsort/counting-sort.js';

const sorts = { insertionSort, mergeSort, quickSort, heapSort, countingSort };

for (const [name, sort] of Object.entries(sorts)) describeSortingFixture(name, sort);
