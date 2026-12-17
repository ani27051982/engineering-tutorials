// Regression: replays fixtures/regression/datastructures/rangequery.json (args = [values]).
//
// Author: Animesh Kumar Dubey
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { SegmentTree } from '../../datastructures/rangequery/segment-tree.js';
import { FenwickTree } from '../../datastructures/rangequery/fenwick-tree.js';

describeKeyedOpScripts('datastructures/rangequery.json', 'segmenttree', (values) => new SegmentTree(values));
describeKeyedOpScripts('datastructures/rangequery.json', 'fenwicktree', (values) => new FenwickTree(values));
