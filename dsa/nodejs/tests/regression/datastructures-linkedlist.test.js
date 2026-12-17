// Regression: replays every operation script in fixtures/regression/datastructures/linkedlist.json.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
//
// Author: Animesh Kumar Dubey
import { describeOpScriptFixture } from '../helpers/fixtures.js';
import { LinkedList } from '../../datastructures/linkedlist/linked-list.js';

describeOpScriptFixture('datastructures/linkedlist.json', () => new LinkedList());
