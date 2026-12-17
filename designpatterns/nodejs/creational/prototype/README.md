# Prototype (Node.js)

**What it is.** New objects are made by cloning a configured example rather
than by building from scratch. Here: `Document.clone()` plus a
`PrototypeRegistry` of named templates.

**When to use it.** Construction is expensive or fiddly (many defaults,
nested sections) and most new objects are "like that one, but...".

## Trade-offs

- **Pro:** cheap creation of pre-configured objects; templates are data.
- **Con:** `clone()` must be kept in sync with every field you add.
- **Con:** deep vs shallow copy is a real decision: shared nested data is the
  classic bug.

**Node.js notes.** `{ ...obj }` and `Object.assign` copy one level only.
`structuredClone(obj)` deep-copies plain data but returns plain objects,
losing the class and its methods. The hand-written `clone()` keeps the result
a `Document`.

## API

| Member | Description |
|---|---|
| `new Document({ title, tags, sections, metadata })` | all optional |
| `addSection(heading, paragraphs?)` | returns the section |
| `clone()` | deep copy, O(size of document) |
| `registry.register(name, doc)` | stores its own copy |
| `registry.create(name)` | fresh clone; unknown → `UnknownPrototypeError` |

## Usage

```js
import { Document, PrototypeRegistry } from './document-prototype.js';

const template = new Document({ title: 'Weekly report', tags: ['draft'] });
template.addSection('Summary');
const registry = new PrototypeRegistry();
registry.register('weekly', template);

const thisWeek = registry.create('weekly');
thisWeek.sections[0].paragraphs.push('Shipped v2');
registry.create('weekly').sections[0].paragraphs; // [] (untouched)
```

## Common mistakes

- Shallow copying, so the clone and the original share arrays.
- Registering the caller's object instead of a copy: later edits leak into
  every future clone.
- Using `structuredClone` and then calling a method on the result.

## How to run

`document-prototype.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node creational/prototype/document-prototype.js
```
