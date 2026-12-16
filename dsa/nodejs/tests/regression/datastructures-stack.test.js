// Regression: replays every operation script in fixtures/regression/datastructures/stack.json.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
import { describeOpScriptFixture } from '../helpers/fixtures.js';
import { Stack } from '../../datastructures/stack/stack.js';

describeOpScriptFixture('datastructures/stack.json', () => new Stack());
