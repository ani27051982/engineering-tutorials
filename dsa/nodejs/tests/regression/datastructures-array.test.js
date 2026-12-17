// Regression: replays every operation script in fixtures/regression/datastructures/array.json.
// Expected values come from tools/generate_fixtures.py; any difference is a bug here.
//
// Author: Animesh Kumar Dubey
import { describeOpScriptFixture } from '../helpers/fixtures.js';
import { DynamicArray } from '../../datastructures/array/dynamic-array.js';

describeOpScriptFixture('datastructures/array.json', () => new DynamicArray());
