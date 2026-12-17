# Prototype

Package `creational.prototype` · tests: `tests/unit/creational/prototype/`, plus the integration and regression suites.

## How to run

`Document.java` has a `main` that runs this lesson on a small example and prints one line per step: an invoice template is registered once, every `create` returns an independent deep copy, and changing a copy's nested sections, tags or metadata never touches the template. An unknown template name is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=creational.prototype.Document
# or without make:
mvn -q compile && java -cp target/classes creational.prototype.Document
```

## Concept
New objects are created by copying a configured template instead of building them from scratch. `Document.deepCopy()` returns a fully independent copy (title, tags, metadata and every `Section` with its own paragraph list), and `PrototypeRegistry` hands out copies of named templates.

## When to use it
- Creating an object is expensive or involves many steps, and many objects start out nearly identical (document templates, game units, default configurations).
- You need a snapshot of an object that will keep changing.

## Trade-offs
| Pro | Con |
|---|---|
| Cheap creation of pre-configured objects | Every class in the graph needs correct copy logic |
| Templates can be added at run time (registry) | Deep copy of large graphs costs O(size) time and memory |
| | Cycles in the object graph need extra care |

**Shallow vs deep:** a shallow copy duplicates the outer object but shares its lists and nested objects, so editing the "copy" edits the template. The unit and regression tests mutate the clone's nested paragraph list and prove the original is untouched.

The method is called `deepCopy()` rather than `clone()` on purpose: `Object.clone()`/`Cloneable` is shallow by default, skips constructors and needs a checked exception (Effective Java, item 13).

## API
| Member | Meaning |
|---|---|
| `Document(String title)` | empty document |
| `Document deepCopy()` | independent copy, O(total size) |
| `tags()`, `metadata()`, `sections()`, `addSection(heading, paragraphs...)`, `setTitle` | live, mutable data |
| `Section.deepCopy()`, `heading()`, `paragraphs()` | nested mutable part |
| `PrototypeRegistry.register(name, doc)` | stores a deep copy of the template |
| `PrototypeRegistry.create(name)` | deep copy of the template; unknown name: `IllegalArgumentException` |

## Usage
```java
PrototypeRegistry templates = new PrototypeRegistry();
templates.register("invoice", new Document("Invoice").addSection("Items"));
Document mine = templates.create("invoice");
mine.sections().get(0).paragraphs().add("1 x Widget"); // template unchanged
```

## Common mistakes
- Copying the list of sections but not each section (the nested lists are then shared).
- Storing the caller's object in the registry instead of a copy, so later edits change the template.
- Deep-copying immutable values such as `String`: harmless but wasted work.
