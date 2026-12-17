// Regression: replays fixtures/regression/datastructures/heap.json.
// "minheap" and "maxheap" hold the same scripts; only the pop order differs.
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { BinaryMinHeap, BinaryMaxHeap } from '../../datastructures/heap/binary-heap.js';
import { PriorityQueue } from '../../datastructures/heap/priority-queue.js';

describeKeyedOpScripts('datastructures/heap.json', 'minheap', () => new BinaryMinHeap());
describeKeyedOpScripts('datastructures/heap.json', 'maxheap', () => new BinaryMaxHeap());
describeKeyedOpScripts('datastructures/heap.json', 'priorityqueue', () => new PriorityQueue());
