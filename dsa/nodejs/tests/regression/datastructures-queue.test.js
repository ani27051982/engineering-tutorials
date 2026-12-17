// Regression: replays every operation script in fixtures/regression/datastructures/queue.json.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
//
// Author: Animesh Kumar Dubey
import { describeOpScriptFixture } from '../helpers/fixtures.js';
import { Queue } from '../../datastructures/queue/queue.js';

describeOpScriptFixture('datastructures/queue.json', () => new Queue());
