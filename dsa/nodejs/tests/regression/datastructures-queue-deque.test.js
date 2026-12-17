// Regression: replays fixtures/regression/datastructures/queue.json key "deque"
// (the FIFO queue's "cases" key stays in datastructures-queue.test.js).
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { Deque } from '../../datastructures/queue/deque.js';

describeKeyedOpScripts('datastructures/queue.json', 'deque', () => new Deque());
