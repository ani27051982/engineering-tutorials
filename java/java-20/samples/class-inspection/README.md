# Sample: class-file versions and access flags (Java 20)

Author: Animesh Kumar Dubey

`src/inventory/Item.java` is compiled by `tests/integration/ClassFileInspectionIntegrationTest`
with `javac --release 8` and `javac --release 20`. The test reads the class-file major version
(52 and 64), maps it with `ClassFileFormatVersion.fromMajor`, loads the class and checks its
`Class.accessFlags()` / `Member.accessFlags()` (ABSTRACT, TRANSIENT, VARARGS, SYNCHRONIZED...).
