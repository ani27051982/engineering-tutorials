# Contract: design-pattern group `gof1` (Abstract Factory, Bridge, Composite, Flyweight)

Reference: `tools/reference/designpatterns_gof1.py`, merged into the fixtures by
`tools/generate_fixtures.py` → `build_designpatterns()`. It writes four files in
`designpatterns/fixtures/regression/`: `abstractfactory.json`, `bridge.json`,
`composite.json` and `flyweight.json`. If this document and the generated fixtures ever
disagree, the fixtures win and the disagreement is a bug to report.

Lesson folders (identical in every language):

| Pattern | Category | Folder |
|---|---|---|
| Abstract Factory | creational | `<lang>/creational/abstractfactory/` |
| Bridge | structural | `<lang>/structural/bridge/` |
| Composite | structural | `<lang>/structural/composite/` |
| Flyweight | structural | `<lang>/structural/flyweight/` |

---------------------------------------------------------------------------------
## 0. Conventions shared by the four fixtures

* Every file has a `cases` list. A case is an **operation script**:
  `{"name", ..., "ops": [[op, ...args], ...], "expected": [...]}`; `expected[i]` is the
  result of `ops[i]`. Operation names are snake_case in the JSON; map them to the
  language's own naming.
* `null`: the operation returns nothing (or its return value is not compared).
* `"error"`: the operation must fail (exception, `Err`, error value, `stop()`), and a
  failed operation **changes nothing**: the next ops see the state from before it.
* Every other value is compared exactly (strings, integers, lists of strings).
* All numbers are integers. All strings in the fixtures are ASCII, so "length" means
  characters and bytes alike.
* Names below are the concept names. Each language uses its own casing:
  `createButton` (Java, Node), `create_button` (Python, Rust, R), `CreateButton` (Go).

Error kinds per language (the fixtures only say `"error"`; unit tests check the kind):

| Concept | Java | Python | Node.js | Go | Rust | R condition class |
|---|---|---|---|---|---|---|
| unknown theme | `UnknownThemeException` (extends `IllegalArgumentException`) | `UnknownThemeError` (`LookupError`) | `UnknownThemeError` | `ErrUnknownTheme` | `WidgetError::UnknownTheme` | `unknown_theme_error` |
| blank widget label | `IllegalArgumentException` | `ValueError` | `InvalidLabelError` | `ErrBlankLabel` | `WidgetError::BlankLabel` | `blank_label_error` |
| channel out of range | `IllegalArgumentException` | `ValueError` | `RangeError` | `ErrNoSuchChannel` | `DeviceError::NoSuchChannel` | `no_such_channel_error` |
| bad node name or negative size | `IllegalArgumentException` | `ValueError` | `InvalidNodeError` | `ErrInvalidName`, `ErrNegativeSize` | `FsError::InvalidName` (size is `u64`) | `invalid_node_error` |
| add to a file | `UnsupportedOperationException` | `NotADirectoryError` | `NotADirectoryError` | `ErrNotADirectory` | `FsError::NotADirectory` | `not_a_directory_error` |
| cycle, second parent, duplicate name | `IllegalStateException` | `TreeError` (`ValueError`) | `TreeError` | `ErrCycle`, `ErrHasParent`, `ErrDuplicateName` | `FsError::Cycle`, `HasParent`, `DuplicateName` | `tree_error` |
| blank tree-type field | `IllegalArgumentException` | `ValueError` | `InvalidTreeTypeError` | `ErrBlankField` | `TreeTypeError::BlankField` | `blank_field_error` |

---------------------------------------------------------------------------------
## 1. Abstract Factory (`abstractfactory.json`)

**Scenario.** A UI widget kit with two themes. A `WidgetFactory` creates a family of
matching products: a `Button` and a `Checkbox`. `LightThemeFactory` makes `LightButton`
and `LightCheckbox`; `DarkThemeFactory` makes `DarkButton` and `DarkCheckbox`. A client
(`LoginDialog`) receives one factory and builds every widget through it, so a light
button can never end up next to a dark checkbox.

| Concept | Members |
|---|---|
| `Button` | `theme()` → `"light"`/`"dark"`, `label()`, `render()` |
| `Checkbox` | `theme()`, `label()`, `isChecked()`, `toggle()` (flips the state, returns nothing), `render()` |
| `WidgetFactory` | `theme()`, `createButton(label)`, `createCheckbox(label, checked)` |
| `LightThemeFactory`, `DarkThemeFactory` | the two concrete factories |
| `factoryFor(theme)` | lookup by theme name; Java: static `WidgetFactories.factoryFor`, plus `WidgetFactories.themes()` |
| `themes()` | the known theme names, sorted: `["dark", "light"]` |
| `LoginDialog(factory)` | `theme()`, `render()` → list of lines, `toggleRemember()` |

Rules:

* `render()` of a button: `[<Theme> Button: <label>]`, `<Theme>` is `Light` or `Dark`.
* `render()` of a checkbox: `[<Theme> Checkbox: <mark> <label>]`, mark `x` when checked
  and `_` when not.
* The label is kept **verbatim** (`" Go "` renders as `[Dark Button:  Go ]`), but a label
  that is empty or only whitespace is an error.
* `factoryFor` trims the name and ignores case (`"  Dark "` → the dark factory). An
  unknown, empty or whitespace-only name is an error.
* `LoginDialog.render()` returns, in this order: the checkbox `Remember me` (unchecked at
  first), the button `Log in`, the button `Cancel`. `toggleRemember()` flips the checkbox.

Fixture: top-level `themes` (`["dark", "light"]`) and `cases`. Ops (each op is
independent; there is no state between ops):

| op | result |
|---|---|
| `["factory", theme]` | `factoryFor(theme).theme()` |
| `["button", theme, label]` | `factoryFor(theme).createButton(label).render()` |
| `["checkbox", theme, label, checked]` | `factoryFor(theme).createCheckbox(label, checked).render()` (`checked` is a JSON boolean) |
| `["dialog", theme]` | `LoginDialog(factoryFor(theme)).render()` |

A failing `factoryFor` makes the whole op `"error"`.

---------------------------------------------------------------------------------
## 2. Bridge (`bridge.json`)

**Scenario.** Remote controls (the *abstraction*) over devices (the *implementation*).
`BasicRemote` and `AdvancedRemote` talk to any `Device` through the `Device` interface
only, so the same remote drives a `Tv` or a `Radio`, and a new remote or a new device is
one new class, not one per combination.

| Concept | Members |
|---|---|
| `Device` | `name()`, `isEnabled()`, `enable()`, `disable()`, `volume()`, `setVolume(v)`, `channel()`, `setChannel(c)`, `channelCount()`, `status()` |
| `Tv` | name `Tv`, starts off, volume 30, channel 1, 99 channels |
| `Radio` | name `Radio`, starts off, volume 20, channel 1, 5 channels (presets) |
| `BasicRemote(device)` | `device()`, `togglePower()`, `volumeUp()`, `volumeDown()`, `channelUp()`, `channelDown()` |
| `AdvancedRemote(device)` | everything `BasicRemote` has, plus `mute()` and `tune(channel)` |
| `VOLUME_STEP` | 10 |

Rules:

* `Device.setVolume(v)` **clamps** to `0..100`; the device owns its physical range.
* `Device.setChannel(c)` with `c` outside `1..channelCount()` is an error and changes nothing.
* `status()`: `<Name>: <on|off>, volume <v>, channel <c>`, e.g. `Tv: on, volume 30, channel 1`.
* `togglePower()` enables a disabled device and disables an enabled one. Volume and
  channel survive a power cycle.
* While the device is **off**, every button except power is ignored: nothing changes and
  nothing is validated (`tune(500)` on a switched-off TV is not an error). This rule lives
  in the remote, which checks `device.isEnabled()` first.
* `volumeUp`/`volumeDown` add/subtract `VOLUME_STEP` and let the device clamp.
* `channelUp` wraps from `channelCount()` to 1; `channelDown` wraps from 1 to
  `channelCount()`. Never compute this with a remainder of a negative number (`%` in
  Java, JavaScript, Go and Rust keeps the sign); write the wrap explicitly.
* `mute()` sets the volume to 0. `tune(c)` calls `setChannel(c)` (error out of range).

Fixture: top-level `devices` (`{"tv": {"name", "volume", "channels"}, "radio": ...}`),
`volume_step` and `cases`. A case has `device` (`"tv"` or `"radio"`), `remote`
(`"basic"` or `"advanced"`), `ops` and `expected`. Build a fresh device and a fresh
remote of that kind per case. Ops: `["power"]`, `["volume_up"]`, `["volume_down"]`,
`["channel_up"]`, `["channel_down"]`, `["mute"]`, `["tune", c]`. The result of every op
is `remote.device().status()` after the op, or `"error"`. `mute` and `tune` on a basic
remote are `"error"`: the basic remote has no such button (in statically typed languages
the method does not exist, so the runner reports the error).

---------------------------------------------------------------------------------
## 3. Composite (`composite.json`)

**Scenario.** A file system. `File` (name, size in bytes) and `Directory` (children) share
one `Node` interface, so code that asks a node for its size, its file count, a search or
a listing never needs to know whether it holds one file or a whole tree.

| Concept | Members |
|---|---|
| `Node` | `name()`, `isDirectory()`, `size()`, `fileCount()`, `findByExtension(ext)`, `listing()`, `add(child)`, `hasParent()`, `contains(node)` |
| `File(name, sizeBytes)` | a leaf |
| `Directory(name)` | a composite; `children()` returns the children sorted by name |

Rules:

* A name must not be empty or whitespace-only and must not contain `/`. A size must be
  `>= 0` (Rust takes `u64`, so a negative size cannot be expressed; the Rust fixture
  runner treats a failed conversion as the error).
* `size()`: a file's own size; a directory's is the sum of its children (empty: 0).
* `fileCount()`: 1 for a file; the number of files below a directory (directories are
  not counted).
* Children are always visited in **ordinal (code point) order of their names**, never in
  locale order: `Build` < `README` < `app.bin` < `src`. (R: `order(method = "radix")`. Java
  and Node.js compare UTF-16 code units, which gives another order only when a name has a
  character above U+FFFF, such as an emoji.)
* `listing()`: one line per node in pre-order; a directory line is `<name>/ (<size> B)`,
  a file line `<name> (<size> B)`; each level of depth adds two spaces of indentation.
* `findByExtension(ext)`: the extension of a name is the text after its **last** dot, and
  a name with no dot or whose only dot is the first character (`.txt`) has none.
  `ext` is given without the dot and compared exactly (case-sensitive). The result is the
  list of matching file paths in listing order; a path starts with the name of the node
  the search was called on and joins names with `/` (`home/notes/todo.txt`). On a file
  it is `[name]` or `[]`.
* `add(child)`:
  * on a file: always an error (a file cannot have children);
  * a directory cannot contain itself: adding the directory itself, or any node whose
    subtree contains this directory (an ancestor), is an error;
  * a node has at most one parent: adding a node that is already inside some directory
    is an error;
  * names are unique within one directory: adding a child whose name is already used
    there is an error;
  * checks happen in that order and a failed `add` changes nothing.
* `contains(node)` is identity-based: true when `node` is this node or is somewhere in
  its subtree.

Fixture: `cases` only. The runner keeps a table *name → node* per case:

| op | effect / result |
|---|---|
| `["dir", name]` | create a `Directory`, store it under `name`; `null`, or `"error"` (nothing stored) |
| `["file", name, size]` | create a `File`; `null` or `"error"`. A later `dir`/`file` op with the same name **replaces** the table entry (the old node stays where it is in any tree) |
| `["add", parent, child]` | `table[parent].add(table[child])`; `null` or `"error"` |
| `["size", n]` | `table[n].size()` |
| `["file_count", n]` | `table[n].fileCount()` |
| `["find", n, ext]` | `table[n].findByExtension(ext)` (list of strings) |
| `["listing", n]` | `table[n].listing()` (list of strings) |

---------------------------------------------------------------------------------
## 4. Flyweight (`flyweight.json`)

**Scenario.** A forest with many trees. The data that many trees share, a `TreeType`
(name, color, texture), is the **intrinsic** state; it is created only through a
`TreeFactory` cache, so each distinct combination exists once. A `Tree` keeps only its
**extrinsic** state: `x`, `y` and a reference to its `TreeType`. A `Forest` plants trees
through the factory and can report how much memory sharing saves.

| Concept | Members |
|---|---|
| `TreeType` | `name()`, `color()`, `texture()`, `draw(x, y)`, `intrinsicBytes()` |
| `TreeFactory` | `getTreeType(name, color, texture)`, `typeCount()` |
| `Tree` | `x()`, `y()`, `type()`, `draw()` |
| `Forest(factory?)` | `plantTree(x, y, name, color, texture)`, `treeCount()`, `typeCount()`, `draw()` → list of lines, `memoryEstimate()` |
| `MemoryEstimate` | `withFlyweight`, `withoutFlyweight`, `saved` (integers) |
| constants | `COORDINATE_BYTES = 16`, `REFERENCE_BYTES = 8` |

Rules:

* `getTreeType` returns the **same object** for the same `(name, color, texture)` and
  creates a new one only for a new combination. The cache key is the three fields kept
  apart (a tuple, a record, a struct, a length-prefixed string), never a plain
  concatenation: `("ab", "c", "d")` and `("a", "bc", "d")` are different types.
* A field that is empty or whitespace-only is an error, checked **before** the cache is
  touched, so a rejected call creates no type and plants no tree.
* `typeCount()` is the number of distinct types the factory has created.
* `TreeType.draw(x, y)` and `Tree.draw()`: `<name> [<color>, <texture>] at (<x>, <y>)`,
  for example `Oak [green, rough] at (-3, 0)`. Coordinates are any integers.
* `Forest.draw()` lists the trees in planting order.
* `intrinsicBytes()` = `len(name) + len(color) + len(texture)`.
* `memoryEstimate()`:
  * `withFlyweight` = `treeCount * (COORDINATE_BYTES + REFERENCE_BYTES)` + the sum of
    `intrinsicBytes()` over every type in the forest's factory;
  * `withoutFlyweight` = the sum over every tree of `COORDINATE_BYTES +
    intrinsicBytes()` of its type (each tree carrying its own copy);
  * `saved` = `withoutFlyweight - withFlyweight`. It is negative while few trees share a
    type: a flyweight costs a reference per object and only pays off through sharing.
* A `Forest` created without a factory makes its own. Two forests may share one factory
  (see the integration tests); `typeCount()` and the memory estimate then count every type
  in that shared factory.

Fixture: top-level `coordinate_bytes`, `reference_bytes` and `cases`. One fresh `Forest`
(with its own factory) per case. Ops:

| op | result |
|---|---|
| `["plant", x, y, name, color, texture]` | `null` or `"error"` |
| `["tree_count"]` | integer |
| `["type_count"]` | integer |
| `["draw"]` | list of strings |
| `["memory"]` | `[withFlyweight, withoutFlyweight, saved]` |
