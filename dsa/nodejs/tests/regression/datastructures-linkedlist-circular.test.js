// Regression: replays fixtures/regression/datastructures/linkedlist.json key "circular".
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { CircularLinkedList } from '../../datastructures/linkedlist/circular-linked-list.js';

describeKeyedOpScripts('datastructures/linkedlist.json', 'circular', () => new CircularLinkedList());
