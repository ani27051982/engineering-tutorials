package com.tutorials.java23.preview.classfile;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_int;

import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Class-File API (JEP 466, <strong>second PREVIEW in Java 23</strong>; first preview JEP 457 in
 * 22, final in Java 24): parse, generate and transform {@code .class} files with a JDK API.
 *
 * <p>Frameworks that generate or rewrite bytecode (proxies, mocking, instrumentation, the JDK's own
 * lambda and records support) used ASM or similar libraries. Those libraries must be updated
 * after every Java release to understand the new class-file version, so the whole ecosystem lags
 * behind the JDK. The Class-File API ships with the JDK and always understands the current format.
 * Its three abstractions:
 * <ul>
 *   <li><b>models</b> (immutable, read): {@link ClassModel}, {@link MethodModel}, ... from
 *       {@code ClassFile.of().parse(bytes)};</li>
 *   <li><b>builders</b> (write): {@code ClassBuilder}, {@code CodeBuilder}, ... in
 *       {@code ClassFile.of().build(desc, handler)};</li>
 *   <li><b>transforms</b> (read + write): a function from elements to builder calls, applied with
 *       {@code ClassFile.of().transform(model, transform)}.</li>
 * </ul>
 * Changes in this second preview (Java 23) include a streamlined {@code CodeBuilder} (old
 * long-form names such as {@code constantInstruction} replaced by {@code loadConstant}) and
 * other small renames; in Java 24 {@code transform} became
 * {@code transformClass}, so this code is tied to Java 23.
 *
 * @author Animesh Kumar Dubey
 */
public final class ClassFileExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23 (second preview), JEP 466]";

    /** Binary name of the class this example generates. */
    public static final String GENERATED = "generated.Calculator";

    private ClassFileExample() {
    }

    /**
     * Generates a class equivalent to:
     * <pre>{@code
     * public final class Calculator {
     *     public static int answer()          { return 42; }
     *     public static int add(int a, int b) { return a + b; }
     *     public static int twice(int a)      { return a + a; }
     * }
     * }</pre>
     *
     * @return the class-file bytes
     */
    public static byte[] generateCalculator() {
        int publicStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(ClassDesc.of(GENERATED), classBuilder -> classBuilder
                .withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)    // typed flags instead of an int mask
                .withSuperclass(CD_Object)
                // withMethodBody(name, descriptor, flags, code): the stack-map frames that the
                // verifier needs are computed automatically, a classic source of ASM bugs.
                .withMethodBody("answer", MethodTypeDesc.of(CD_int), publicStatic,
                        code -> code.bipush(42).ireturn())
                .withMethodBody("add", MethodTypeDesc.of(CD_int, CD_int, CD_int), publicStatic,
                        code -> code.iload(0).iload(1).iadd().ireturn())
                .withMethodBody("twice", MethodTypeDesc.of(CD_int, CD_int), publicStatic,
                        code -> code.iload(0).dup().iadd().ireturn()));
    }

    /**
     * Parses class bytes and lists "name descriptor" for each method, in declaration order.
     *
     * @param bytes class-file bytes
     * @return one entry per method
     */
    public static List<String> methods(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        List<String> result = new ArrayList<>();
        for (MethodModel method : model.methods()) {
            result.add(method.methodName().stringValue() + " " + method.methodTypeSymbol().descriptorString());
        }
        return result;
    }

    /**
     * Transforms a class: copies every element except the method called {@code name}.
     * {@code ClassTransform.dropping} is the simplest transform; others rewrite method bodies.
     *
     * @param bytes original class
     * @param name method to remove
     * @return the new class-file bytes
     */
    public static byte[] withoutMethod(byte[] bytes, String name) {
        ClassModel model = ClassFile.of().parse(bytes);
        ClassTransform drop = ClassTransform.dropping(element ->
                element instanceof MethodModel m && m.methodName().equalsString(name));
        return ClassFile.of().transform(model, drop); // renamed transformClass in Java 24
    }

    /**
     * Runs the JDK verifier over class bytes without loading them.
     *
     * @param bytes class-file bytes
     * @return the number of verification errors (0 for well-formed code)
     */
    public static int verificationErrors(byte[] bytes) {
        return ClassFile.of().verify(bytes).size();
    }

    /** Defines classes from bytes; each instance is a fresh namespace. */
    static final class BytesClassLoader extends ClassLoader {

        /** Uses this example's loader as parent, so java.lang types resolve normally. */
        BytesClassLoader() {
            super(ClassFileExample.class.getClassLoader());
        }

        /**
         * Turns bytes into a {@code Class}.
         *
         * @param name binary class name
         * @param bytes class-file bytes
         * @return the defined class
         */
        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /**
     * Loads the generated class and calls its methods reflectively.
     *
     * @param a first argument
     * @param b second argument
     * @return e.g. "answer()=42 add(20,22)=42 twice(21)=42"
     * @throws ReflectiveOperationException if loading or calling fails
     */
    public static String loadAndRun(int a, int b) throws ReflectiveOperationException {
        Class<?> calculator = new BytesClassLoader().define(GENERATED, generateCalculator());
        Method answer = calculator.getMethod("answer");
        Method add = calculator.getMethod("add", int.class, int.class);
        Method twice = calculator.getMethod("twice", int.class);
        return "answer()=" + answer.invoke(null) + " add(" + a + "," + b + ")=" + add.invoke(null, a, b)
                + " twice(" + b + ")=" + twice.invoke(null, b);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Class-File API " + STATUS + " ==");
        byte[] bytes = generateCalculator();
        out.println("generated class: " + ClassFile.of().parse(bytes).thisClass().asInternalName());
        out.println("methods: " + methods(bytes));
        out.println("verification errors: " + verificationErrors(bytes));
        out.println("after dropping add: " + methods(withoutMethod(bytes, "add")));
        try {
            out.println("loaded and called: " + loadAndRun(20, 22));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
