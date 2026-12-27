package com.tutorials.java19.preview.patternswitch;

import java.io.PrintStream;

/**
 * JEP 427 (PREVIEW in Java 19, third preview): pattern matching for {@code switch}.
 *
 * <p>Pattern matching lets a {@code case} label test the type (and, with JEP 405 record
 * patterns, the structure) of the selector. What this third preview changed from Java 18:
 * <ul>
 *   <li>guards are written with the contextual keyword {@code when}
 *       ({@code case Neg n when n.operand() instanceof Const c}) instead of {@code &&};</li>
 *   <li>a pattern switch without {@code case null} always throws {@link NullPointerException}
 *       for a null selector, exactly like a classic switch: in Java 18 a type pattern that covers
 *       the whole selector type ({@code case Object o}) still matched null. {@code default} does
 *       not match null; write {@code case null, default ->} to handle both together.</li>
 * </ul>
 * Still the same: exhaustiveness over sealed types (no default needed), dominance checks, and
 * the compile error for a case that can never be reached. This lesson evaluates and simplifies
 * a tiny arithmetic expression tree, the classic use case for sealed types + patterns.
 *
 * @author Animesh Kumar Dubey
 */
public final class ExpressionEvaluator {

    /** An arithmetic expression: sealed, so a switch over it can be exhaustive. */
    public sealed interface Expr permits Const, Neg, Add, Mul {
    }

    /** A constant. */
    public record Const(int value) implements Expr {
    }

    /** Negation. */
    public record Neg(Expr operand) implements Expr {
    }

    /** Sum. */
    public record Add(Expr left, Expr right) implements Expr {
    }

    /** Product. */
    public record Mul(Expr left, Expr right) implements Expr {
    }

    private ExpressionEvaluator() {
    }

    /** Evaluates an expression. Exhaustive over the sealed interface: no default branch. */
    public static int eval(Expr expr) {
        return switch (expr) {
            case Const c -> c.value();
            case Neg n -> -eval(n.operand());
            case Add a -> eval(a.left()) + eval(a.right());
            case Mul m -> eval(m.left()) * eval(m.right());
        };
    }

    /**
     * One simplification step using guards: x*0 = 0, x*1 = x, x+0 = x, --x = x. The guarded
     * cases come first; the unguarded ones after them catch everything else.
     */
    public static Expr simplify(Expr expr) {
        return switch (expr) {
            case Mul m when isConst(m.right(), 0) || isConst(m.left(), 0) -> new Const(0);
            case Mul m when isConst(m.right(), 1) -> simplify(m.left());
            case Mul m when isConst(m.left(), 1) -> simplify(m.right());
            case Add a when isConst(a.right(), 0) -> simplify(a.left());
            case Add a when isConst(a.left(), 0) -> simplify(a.right());
            case Neg n when n.operand() instanceof Neg inner -> simplify(inner.operand());
            case Mul m -> new Mul(simplify(m.left()), simplify(m.right()));
            case Add a -> new Add(simplify(a.left()), simplify(a.right()));
            case Neg n -> new Neg(simplify(n.operand()));
            case Const c -> c;
        };
    }

    private static boolean isConst(Expr e, int value) {
        return e instanceof Const c && c.value() == value;
    }

    /** Pretty-prints an expression with the minimum of parentheses for this demo. */
    public static String show(Expr expr) {
        return switch (expr) {
            case Const c -> Integer.toString(c.value());
            case Neg n -> "-" + show(n.operand());
            case Add a -> "(" + show(a.left()) + " + " + show(a.right()) + ")";
            case Mul m -> show(m.left()) + " * " + show(m.right());
        };
    }

    /** Classifies any object; {@code case null, default} handles null and everything else together. */
    public static String classify(Object o) {
        return switch (o) {
            case Expr e -> "expression " + show(e);
            case String s when s.isBlank() -> "blank text";
            case String s -> "text \"" + s + "\"";
            case null, default -> "unsupported: " + o;
        };
    }

    /** Without case null, a null selector throws NullPointerException (Java 19 semantics). */
    public static String kindWithoutNullCase(Object o) {
        return switch (o) {
            case Expr e -> "expression";
            default -> "other";
        };
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 19, JEP 427 (3rd preview)] pattern matching for switch with 'when' guards");
        Expr e = new Add(new Mul(new Const(3), new Const(1)), new Neg(new Neg(new Add(new Const(4), new Const(0)))));
        out.println("expr       = " + show(e));
        out.println("eval       = " + eval(e));
        Expr simple = simplify(e);
        out.println("simplified = " + show(simple) + " (eval " + eval(simple) + ")");
        out.println("x * 0      = " + show(simplify(new Mul(new Add(new Const(7), new Const(8)), new Const(0)))));
        out.println("classify(Const 5) = " + classify(new Const(5)));
        out.println("classify(\"  \") = " + classify("  "));
        out.println("classify(\"hi\") = " + classify("hi"));
        out.println("classify(42) = " + classify(42));
        out.println("classify(null) = " + classify(null));
        try {
            kindWithoutNullCase(null);
        } catch (NullPointerException ex) {
            out.println("switch without case null on null -> NullPointerException");
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 19). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
