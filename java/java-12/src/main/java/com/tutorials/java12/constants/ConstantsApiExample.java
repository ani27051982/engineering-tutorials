package com.tutorials.java12.constants;

import java.io.PrintStream;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;

/**
 * The JVM Constants API, {@code java.lang.constant} (JEP 334, Java 12).
 *
 * <p>Class files hold a <i>constant pool</i>: class names, method types, method handles, strings,
 * numbers... Tools that read or generate bytecode (compilers, bytecode libraries, the
 * {@code invokedynamic} machinery) need to talk about those constants <i>symbolically</i>, without
 * loading the classes they mention. Loading a {@code Class} just to describe it is slow, may run
 * static initialisers and may fail if the class is not on the class path.
 *
 * <p>The API gives nominal descriptors ("descriptions by name"):
 * <ul>
 *   <li>{@link ClassDesc}: a class, interface, array or primitive, e.g. {@code Ljava/lang/String;}</li>
 *   <li>{@link MethodTypeDesc}: a method type, e.g. {@code (Ljava/lang/String;)I}</li>
 *   <li>{@link MethodHandleDesc}/{@link DirectMethodHandleDesc}: a method handle (virtual, static,
 *       constructor, getter...)</li>
 *   <li>{@link ConstantDesc}: the common supertype; {@code resolveConstantDesc(lookup)} turns a
 *       description into the live object (a {@code Class}, {@code MethodType}, {@code MethodHandle}).</li>
 *   <li>{@link java.lang.constant.Constable}: implemented by types that can describe themselves,
 *       e.g. {@code String}, {@code Integer}, {@code Class}, {@code MethodType}, enums; their
 *       {@code describeConstable()} returns an {@code Optional<ConstantDesc>}.</li>
 * </ul>
 * Java 12 also added {@code Class.arrayType()}, {@code Class.componentType()} and
 * {@code Class.descriptorString()} (from {@code java.lang.invoke.TypeDescriptor}).
 *
 * <p>Status: Standard (JEP 334). Mostly for library and tool authors; application code rarely
 * needs it directly.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConstantsApiExample {

    private ConstantsApiExample() {
    }

    /** Describes a class by name only: nothing is loaded. */
    public static ClassDesc describeClass(String binaryName) {
        return ClassDesc.of(binaryName);
    }

    /** The JVM descriptor of {@code int foo(String)}: {@code (Ljava/lang/String;)I}. */
    public static MethodTypeDesc stringToInt() {
        return MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_String);
    }

    /** A symbolic reference to the instance method {@code String.length()}. */
    public static DirectMethodHandleDesc stringLength() {
        return MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.VIRTUAL,
                ConstantDescs.CD_String, "length", MethodTypeDesc.of(ConstantDescs.CD_int));
    }

    /**
     * Resolves the symbolic {@code String.length()} into a live {@link MethodHandle} and calls it.
     *
     * @throws Throwable whatever resolving or invoking the handle throws
     */
    public static int invokeLength(String text) throws Throwable {
        MethodHandle handle = (MethodHandle) stringLength().resolveConstantDesc(MethodHandles.lookup());
        return (int) handle.invokeExact(text);
    }

    /** {@code Constable.describeConstable()}: many JDK types can produce their own descriptor. */
    public static Optional<? extends ConstantDesc> describe(java.lang.constant.Constable value) {
        return value.describeConstable();
    }

    /**
     * Resolves a description back to a live class.
     *
     * @throws ReflectiveOperationException when the class cannot be found (it is only loaded now)
     */
    public static Class<?> resolve(ClassDesc desc) throws ReflectiveOperationException {
        // In the Java 12 API ConstantDesc.resolveConstantDesc returns Object, hence the cast.
        return (Class<?>) desc.resolveConstantDesc(MethodHandles.lookup());
    }

    /** Prints the walkthrough; only descriptor strings are printed (toString formats may change). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12, JEP 334] JVM Constants API (java.lang.constant)");
        ClassDesc list = describeClass("java.util.List");
        out.println("ClassDesc.of(\"java.util.List\"): descriptor " + list.descriptorString()
                + ", displayName " + list.displayName() + ", package " + list.packageName());
        ClassDesc listArray = list.arrayType();
        out.println("arrayType(): " + listArray.descriptorString() + ", isArray " + listArray.isArray()
                + ", componentType " + listArray.componentType().displayName());
        out.println("ConstantDescs.CD_int: " + ConstantDescs.CD_int.descriptorString()
                + ", isPrimitive " + ConstantDescs.CD_int.isPrimitive());
        out.println("int (String) method type: " + stringToInt().descriptorString()
                + " = " + stringToInt().displayDescriptor());
        out.println("never-loaded class: " + describeClass("com.example.DoesNotExist").descriptorString());
        try {
            out.println("String.length() via resolved handle on \"constants\": " + invokeLength("constants"));
            out.println("resolve(ClassDesc java.util.List) == List.class: " + (resolve(list) == java.util.List.class));
        } catch (Throwable t) {
            out.println("resolution failed: " + t);
        }
        out.println("\"hi\".describeConstable() = " + describe("hi").orElseThrow());
        out.println("Integer.valueOf(42).describeConstable() = " + describe(42).orElseThrow());
        out.println("String.class.describeConstable() descriptor = "
                + String.class.describeConstable().orElseThrow().descriptorString());
        out.println("MethodType (String)int describeConstable descriptor = "
                + MethodType.methodType(int.class, String.class).describeConstable().orElseThrow().descriptorString());
        out.println("Class.arrayType: " + String.class.arrayType().getSimpleName()
                + ", componentType: " + int[].class.componentType()
                + ", descriptorString: " + int[][].class.descriptorString());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
