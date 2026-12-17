package com.tutorials.java24.classfile;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_void;
import static java.lang.constant.ConstantDescs.INIT_NAME;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Class-File API (JEP 484, standard in Java 24 after previews in 22 and 23): the package
 * {@code java.lang.classfile} parses, generates and transforms {@code .class} files.
 *
 * <p>The problem it solves: frameworks (Spring, Hibernate, Mockito, the JDK itself) generate
 * bytecode with third-party libraries such as ASM. Those libraries must be updated for every new
 * class-file version, so they lag behind the JDK; a framework on a new JDK breaks until ASM
 * catches up. The JDK now ships an API that always understands the current class-file format.
 *
 * <p>Three operations, three examples:
 * <ul>
 *   <li><b>build</b>: {@link #buildCalculatorClass()} creates a class with two static methods
 *       from nothing, using a fluent {@code CodeBuilder} ({@code iload}, {@code iadd}...);</li>
 *   <li><b>parse</b>: {@link #methodsOf(byte[])} lists the methods of any class file;</li>
 *   <li><b>transform</b>: {@link #dropMethod(byte[], String)} copies a class while removing one
 *       method, the typical shape of instrumentation code.</li>
 * </ul>
 * The generated class is loaded with a tiny class loader and called through reflection.
 *
 * @author Animesh Kumar Dubey
 */
public final class ClassFileApiExample {

    /** Binary name of the generated class. */
    public static final String GENERATED_CLASS = "generated.Calculator";

    private ClassFileApiExample() {
    }

    /**
     * Generates a class equivalent to:
     * <pre>
     * public final class Calculator {
     *     public Calculator() { super(); }
     *     public static int add(int a, int b) { return a + b; }
     *     public static String greet(String name) { return "Hello, ".concat(name); }
     * }
     * </pre>
     *
     * @return the class-file bytes
     */
    public static byte[] buildCalculatorClass() {
        ClassDesc calculator = ClassDesc.of(GENERATED_CLASS);
        return ClassFile.of().build(calculator, cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
                // Constructor: load `this`, call Object.<init>, return.
                .withMethodBody(INIT_NAME, MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .invokespecial(CD_Object, INIT_NAME, MethodTypeDesc.of(CD_void))
                        .return_())
                // static int add(int, int): local slots 0 and 1 hold the two ints.
                .withMethodBody("add", MethodTypeDesc.of(CD_int, CD_int, CD_int), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .iload(0)
                        .iload(1)
                        .iadd()
                        .ireturn())
                // static String greet(String): "Hello, ".concat(name)
                .withMethodBody("greet", MethodTypeDesc.of(CD_String, CD_String), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .ldc("Hello, ")
                        .aload(0)
                        .invokevirtual(CD_String, "concat", MethodTypeDesc.of(CD_String, CD_String))
                        .areturn()));
    }

    /** A class loader that defines exactly one class from bytes. */
    private static final class ByteArrayClassLoader extends ClassLoader {
        private final String name;
        private final byte[] bytes;

        ByteArrayClassLoader(String name, byte[] bytes) {
            super(ClassFileApiExample.class.getClassLoader());
            this.name = name;
            this.bytes = bytes;
        }

        @Override
        protected Class<?> findClass(String className) throws ClassNotFoundException {
            if (className.equals(name)) {
                return defineClass(name, bytes, 0, bytes.length);
            }
            throw new ClassNotFoundException(className);
        }
    }

    /**
     * Loads class bytes and calls one of its static methods.
     *
     * @param bytes class-file bytes
     * @param className binary name of the class
     * @param method method name
     * @param parameterTypes parameter types of the method
     * @param args arguments
     * @return the method's result
     * @throws ReflectiveOperationException if loading or invoking fails
     */
    public static Object callStatic(byte[] bytes, String className, String method, Class<?>[] parameterTypes, Object... args)
            throws ReflectiveOperationException {
        Class<?> type = new ByteArrayClassLoader(className, bytes).loadClass(className);
        Method m = type.getMethod(method, parameterTypes);
        return m.invoke(null, args); // static method: no receiver
    }

    /**
     * Parses a class file and lists its methods as "name descriptor", in class-file order.
     *
     * @param bytes class-file bytes
     * @return one entry per method
     */
    public static List<String> methodsOf(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        return model.methods().stream()
                .map(m -> m.methodName().stringValue() + " " + m.methodType().stringValue())
                .toList();
    }

    /**
     * Reads the class file of a class on the class path (e.g. a JDK class).
     *
     * @param type the class
     * @return its bytes
     */
    public static byte[] bytesOf(Class<?> type) {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("no class file for " + type.getName());
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Copies a class without one method. {@code ClassTransform.dropping} drops every class element
     * (method, field, attribute) the predicate selects and keeps the rest unchanged.
     *
     * @param bytes original class file
     * @param methodName name of the method(s) to remove
     * @return the transformed class file
     */
    public static byte[] dropMethod(byte[] bytes, String methodName) {
        ClassFile classFile = ClassFile.of();
        ClassModel model = classFile.parse(bytes);
        ClassTransform dropIt = ClassTransform.dropping((ClassElement element) ->
                element instanceof MethodModel method && method.methodName().equalsString(methodName));
        return classFile.transformClass(model, dropIt);
    }

    /**
     * Major class-file version of a class file (Java 24 writes 68).
     *
     * @param bytes class-file bytes
     * @return the major version
     */
    public static int majorVersion(byte[] bytes) {
        return ClassFile.of().parse(bytes).majorVersion();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Class-File API (JEP 484, standard in Java 24) ==");
        byte[] generated = buildCalculatorClass();
        out.println("generated " + GENERATED_CLASS + ", methods: " + methodsOf(generated));
        try {
            out.println("add(2, 3) = " + callStatic(generated, GENERATED_CLASS, "add", new Class<?>[] {int.class, int.class}, 2, 3));
            out.println("greet(\"bytecode\") = " + callStatic(generated, GENERATED_CLASS, "greet", new Class<?>[] {String.class}, "bytecode"));
            byte[] trimmed = dropMethod(generated, "greet");
            out.println("after dropping greet: " + methodsOf(trimmed));
            try {
                callStatic(trimmed, GENERATED_CLASS, "greet", new Class<?>[] {String.class}, "x");
            } catch (NoSuchMethodException e) {
                out.println("calling greet on the transformed class -> NoSuchMethodException");
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        out.println("java.lang.Record methods (parsed from the JDK): " + methodsOf(bytesOf(Record.class)).stream().map(s -> s.split(" ")[0]).sorted().toList());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
