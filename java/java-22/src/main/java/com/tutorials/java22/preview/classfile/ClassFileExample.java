package com.tutorials.java22.preview.classfile;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_int;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Class-File API (JEP 457, <strong>PREVIEW in Java 22</strong>; standard in Java 24): parse,
 * generate and transform {@code .class} files with a JDK API in {@code java.lang.classfile}.
 *
 * <p>Frameworks (Spring, Hibernate, Mockito, agents) generate bytecode at run time with ASM,
 * cglib or ByteBuddy. Those libraries must be updated for every new class-file version, so they
 * always lag the JDK, which slowed JDK adoption. The JDK itself shipped an internal copy of ASM. The
 * Class-File API is the JDK's own, always up to date:
 * <ul>
 *   <li>{@code ClassFile.of().parse(bytes)} gives an immutable {@link ClassModel} tree
 *       (methods, fields, attributes, instructions), friendly to pattern matching;</li>
 *   <li>{@code ClassFile.of().build(desc, classBuilder -> ...)} generates bytes with builders;
 *       stack maps and max stack are computed for you;</li>
 *   <li>transforms combine the two (parse, filter or rewrite elements, build).</li>
 * </ul>
 * The API changed between previews (Java 23 renamed several methods), so this code is Java 22 only.
 *
 * @author Animesh Kumar Dubey
 */
public final class ClassFileExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22, JEP 457]";

    /** Name of the class this example generates. */
    public static final String GENERATED = "generated.Calculator";

    private ClassFileExample() {
    }

    /**
     * Generates {@code public final class generated.Calculator} with two static methods:
     * {@code int answer()} returning 42 and {@code int add(int, int)}.
     *
     * @return the class-file bytes
     */
    public static byte[] generateCalculator() {
        return ClassFile.of().build(ClassDesc.of(GENERATED), classBuilder -> classBuilder
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
                .withSuperclass(CD_Object)
                // static int answer() { return 42; }
                .withMethodBody("answer", MethodTypeDesc.of(CD_int), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                        code -> code.bipush(42).ireturn())
                // static int add(int a, int b) { return a + b; }  (static: locals 0 and 1 are a and b)
                .withMethodBody("add", MethodTypeDesc.of(CD_int, CD_int, CD_int),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                        code -> code.iload(0).iload(1).iadd().ireturn()));
    }

    /**
     * Lists the methods of a class file as "name descriptor", in declaration order.
     *
     * @param bytes class-file bytes
     * @return method signatures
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
     * Returns the internal name of the class in the bytes, e.g. "generated/Calculator".
     *
     * @param bytes class-file bytes
     * @return the internal class name
     */
    public static String className(byte[] bytes) {
        return ClassFile.of().parse(bytes).thisClass().asInternalName();
    }

    /**
     * Reads this tutorial's own compiled class and lists its public methods (lambdas filtered),
     * sorted: the parser works on any class file, not only generated ones.
     *
     * @return method names
     * @throws IOException if the class file cannot be read
     */
    public static List<String> ownPublicMethods() throws IOException {
        try (InputStream in = ClassFileExample.class.getResourceAsStream("ClassFileExample.class")) {
            ClassModel model = ClassFile.of().parse(in.readAllBytes());
            List<String> names = new ArrayList<>();
            for (MethodModel method : model.methods()) {
                boolean isPublic = (method.flags().flagsMask() & ClassFile.ACC_PUBLIC) != 0;
                if (isPublic) {
                    names.add(method.methodName().stringValue());
                }
            }
            names.sort(null);
            return names;
        }
    }

    /** Minimal class loader that defines a class from bytes. */
    static final class BytesClassLoader extends ClassLoader {

        BytesClassLoader() {
            super(ClassFileExample.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /**
     * Loads the generated class and calls its methods through reflection.
     *
     * @param a first operand for {@code add}
     * @param b second operand
     * @return "answer()=42 add(a,b)=a+b"
     * @throws ReflectiveOperationException if loading or calling fails
     */
    public static String loadAndRun(int a, int b) throws ReflectiveOperationException {
        Class<?> calculator = new BytesClassLoader().define(GENERATED, generateCalculator());
        Method answer = calculator.getMethod("answer");
        Method add = calculator.getMethod("add", int.class, int.class);
        return "answer()=" + answer.invoke(null) + " add(" + a + "," + b + ")=" + add.invoke(null, a, b);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Class-File API " + STATUS + " ==");
        byte[] bytes = generateCalculator();
        out.println("generated class: " + className(bytes));
        out.println("methods: " + methods(bytes));
        try {
            out.println("loaded and called: " + loadAndRun(20, 22));
            out.println("public methods of ClassFileExample: " + ownPublicMethods());
        } catch (ReflectiveOperationException | IOException e) {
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
