// Regression: replays fixtures/regression/datastructures/linkedlist.json key "doubly"
// (the singly list's "cases" key stays in datastructures-linkedlist.test.js).
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { DoublyLinkedList } from '../../datastructures/linkedlist/doubly-linked-list.js';

describeKeyedOpScripts('datastructures/linkedlist.json', 'doubly', () => new DoublyLinkedList());
