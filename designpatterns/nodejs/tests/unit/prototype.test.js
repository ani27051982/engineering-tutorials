// Unit tests: creational/prototype
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Document, PrototypeRegistry, UnknownPrototypeError } from '../../creational/prototype/document-prototype.js';

function sample() {
  const doc = new Document({ title: 'Report', tags: ['draft'], metadata: { author: 'sam' } });
  doc.addSection('Intro', ['Hello']);
  return doc;
}

test('clone copies every value', () => {
  const original = sample();
  const copy = original.clone();
  assert.ok(copy instanceof Document);
  assert.notEqual(copy, original);
  assert.deepEqual(copy, original);
});

test('mutating the clone leaves the original untouched (deep copy)', () => {
  const original = sample();
  const copy = original.clone();
  copy.title = 'Copy';
  copy.tags.push('final');
  copy.sections[0].paragraphs.push('More');
  copy.sections[0].heading = 'Changed';
  copy.addSection('Appendix');
  copy.metadata.author = 'alex';

  assert.equal(original.title, 'Report');
  assert.deepEqual(original.tags, ['draft']);
  assert.deepEqual(original.sections, [{ heading: 'Intro', paragraphs: ['Hello'] }]);
  assert.equal(original.metadata.author, 'sam');
});

test('addSection keeps its own copy of the paragraphs', () => {
  const paragraphs = ['Hello'];
  const doc = new Document();
  doc.addSection('Intro', paragraphs);
  paragraphs.push('added by the caller');
  assert.deepEqual(doc.sections[0].paragraphs, ['Hello']);
});

test('registry hands out independent clones', () => {
  const registry = new PrototypeRegistry();
  registry.register('report', sample());
  const a = registry.create('report');
  const b = registry.create('report');
  a.tags.push('changed');
  assert.deepEqual(b.tags, ['draft']);
  assert.deepEqual(registry.names(), ['report']);
});

test('registry keeps its own copy of the registered prototype', () => {
  const registry = new PrototypeRegistry();
  const proto = sample();
  registry.register('report', proto);
  proto.title = 'mutated after register';
  assert.equal(registry.create('report').title, 'Report');
});

test('unknown prototype is an error', () => {
  assert.throws(() => new PrototypeRegistry().create('missing'), UnknownPrototypeError);
});

test('default document is empty', () => {
  const doc = new Document();
  assert.equal(doc.title, 'Untitled');
  assert.deepEqual(doc.clone().sections, []);
});
