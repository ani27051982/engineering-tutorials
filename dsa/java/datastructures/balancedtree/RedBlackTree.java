package datastructures.balancedtree;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A red-black tree, following CLRS (Cormen et al., <i>Introduction to Algorithms</i>, 3rd/4th
 * edition) RB-INSERT / RB-DELETE and their fix-ups literally, with a sentinel {@code nil} node.
 *
 * <p>Every node is red or black, and:
 * <ol>
 *   <li>the root is black;</li>
 *   <li>a red node has no red child;</li>
 *   <li>every path from a node down to a {@code nil} leaf passes the same number of black
 *       nodes (its black height).</li>
 * </ol>
 * Rule 3 makes the shortest root-to-leaf path all black and rule 2 lets the longest one at most
 * alternate, so no path is more than twice another: height {@code <= 2 * log2(n + 1)}. Compared
 * with AVL the balance is looser (slightly slower lookups) but repairs are cheaper: at most two
 * rotations per insert and three per delete, which is why {@link java.util.TreeMap} uses it.
 *
 * <p><b>Why a sentinel?</b> One shared black {@code nil} node stands for every missing child and
 * for the root's parent. The delete fix-up starts at the node {@code x} that moved into the
 * removed position, which is often a leaf, i.e. {@code nil}; it still needs {@code x.parent} to
 * find {@code x}'s sibling. With a real {@code null} there would be no parent to ask; with the
 * sentinel, {@code transplant} records it ({@code nil.parent} is temporarily meaningful).
 *
 * <p>Fixed choices (they decide the exact shapes and colours the fixtures compare): a new node
 * is red; a node with two children is replaced by its in-order SUCCESSOR, which takes over the
 * removed node's colour; the delete fix-up runs iff the colour actually removed from the tree was
 * black. Left-leaning red-black trees give different shapes and are not this lesson.
 *
 * <p>Complexity: insert, remove, contains, min, max O(log n); traversals, validate O(n); size
 * O(1), height O(n) (computed, not cached). Space O(n).
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class RedBlackTree<T extends Comparable<? super T>> {

    /** Node colour. */
    public enum Color {
        /** A red node: may not have a red child. */
        RED("R"),
        /** A black node: counted in black heights. */
        BLACK("B");

        private final String symbol;

        Color(String symbol) {
            this.symbol = symbol;
        }

        /**
         * One-letter name used in the shared fixtures.
         *
         * @return {@code "R"} or {@code "B"}
         */
        public String symbol() {
            return symbol;
        }
    }

    /**
     * A value with its node's colour, as listed by {@link #preorderColors()}.
     *
     * @param value the node's value
     * @param color the node's colour
     * @param <T>   element type
     */
    public record ColoredValue<T>(T value, Color color) {
    }

    /** A node; every child/parent pointer is a real node or the sentinel, never null. */
    private static final class Node<T> {
        T value;
        Color color;
        Node<T> left;
        Node<T> right;
        Node<T> parent;

        Node(T value, Color color, Node<T> nil) {
            this.value = value;
            this.color = color;
            this.left = nil;
            this.right = nil;
            this.parent = nil;
        }
    }

    private final Node<T> nil;
    private Node<T> root;
    private int size;

    /** Creates an empty tree (just the black sentinel). */
    public RedBlackTree() {
        nil = new Node<>(null, Color.BLACK, null);
        nil.left = nil;
        nil.right = nil;
        nil.parent = nil;
        root = nil;
    }

    // ---- rotations (CLRS LEFT-ROTATE / RIGHT-ROTATE) ------------------------------------------

    /** {@code x}'s right child {@code y} takes {@code x}'s place; {@code x} becomes y's left. */
    private void leftRotate(Node<T> x) {
        Node<T> y = x.right;
        x.right = y.left;
        if (y.left != nil) {
            y.left.parent = x;
        }
        y.parent = x.parent;
        if (x.parent == nil) {
            root = y;
        } else if (x == x.parent.left) {
            x.parent.left = y;
        } else {
            x.parent.right = y;
        }
        y.left = x;
        x.parent = y;
    }

    /** Mirror image of {@link #leftRotate}. */
    private void rightRotate(Node<T> x) {
        Node<T> y = x.left;
        x.left = y.right;
        if (y.right != nil) {
            y.right.parent = x;
        }
        y.parent = x.parent;
        if (x.parent == nil) {
            root = y;
        } else if (x == x.parent.right) {
            x.parent.right = y;
        } else {
            x.parent.left = y;
        }
        y.right = x;
        x.parent = y;
    }

    // ---- insert ---------------------------------------------------------------------------------

    /**
     * Inserts {@code value} as a red leaf (keeps every black height), then repairs a possible
     * red-red violation with {@code insertFixup}. O(log n).
     *
     * @param value the value to add
     * @return {@code true} if added, {@code false} if it was already present
     */
    public boolean insert(T value) {
        Node<T> parent = nil;
        Node<T> n = root;
        while (n != nil) {
            int cmp = value.compareTo(n.value);
            if (cmp == 0) {
                return false;
            }
            parent = n;
            n = cmp < 0 ? n.left : n.right;
        }
        Node<T> z = new Node<>(value, Color.RED, nil);
        z.parent = parent;
        if (parent == nil) {
            root = z;
        } else if (value.compareTo(parent.value) < 0) {
            parent.left = z;
        } else {
            parent.right = z;
        }
        insertFixup(z);
        size++;
        return true;
    }

    /**
     * While z's parent is red (two reds in a row):
     * <ul>
     *   <li>case 1, uncle red: recolour parent and uncle black, grandparent red, and continue
     *       from the grandparent (the violation may have moved up);</li>
     *   <li>case 2, uncle black and z an "inner" child: rotate at the parent so z becomes an
     *       outer child (turns case 2 into case 3);</li>
     *   <li>case 3, uncle black and z an outer child: recolour parent black and grandparent red,
     *       rotate at the grandparent; done.</li>
     * </ul>
     * Finally the root is coloured black: case 1 may have reddened it.
     */
    private void insertFixup(Node<T> z) {
        while (z.parent.color == Color.RED) {
            if (z.parent == z.parent.parent.left) {
                Node<T> uncle = z.parent.parent.right;
                if (uncle.color == Color.RED) {
                    z.parent.color = Color.BLACK;
                    uncle.color = Color.BLACK;
                    z.parent.parent.color = Color.RED;
                    z = z.parent.parent;
                } else {
                    if (z == z.parent.right) {
                        z = z.parent;
                        leftRotate(z);
                    }
                    z.parent.color = Color.BLACK;
                    z.parent.parent.color = Color.RED;
                    rightRotate(z.parent.parent);
                }
            } else {
                Node<T> uncle = z.parent.parent.left;
                if (uncle.color == Color.RED) {
                    z.parent.color = Color.BLACK;
                    uncle.color = Color.BLACK;
                    z.parent.parent.color = Color.RED;
                    z = z.parent.parent;
                } else {
                    if (z == z.parent.left) {
                        z = z.parent;
                        rightRotate(z);
                    }
                    z.parent.color = Color.BLACK;
                    z.parent.parent.color = Color.RED;
                    leftRotate(z.parent.parent);
                }
            }
        }
        root.color = Color.BLACK;
    }

    // ---- delete ---------------------------------------------------------------------------------

    /** Replaces the subtree rooted at {@code u} with the one rooted at {@code v}. */
    private void transplant(Node<T> u, Node<T> v) {
        if (u.parent == nil) {
            root = v;
        } else if (u == u.parent.left) {
            u.parent.left = v;
        } else {
            u.parent.right = v;
        }
        v.parent = u.parent; // assigned even when v is the sentinel: deleteFixup relies on it
    }

    private Node<T> minimum(Node<T> n) {
        while (n.left != nil) {
            n = n.left;
        }
        return n;
    }

    /**
     * Removes {@code value} (CLRS RB-DELETE). If the colour that disappears from its position is
     * black, every path through that position lost one black node, and {@code deleteFixup}
     * repairs it. O(log n).
     *
     * @param value the value to remove
     * @return {@code true} if removed, {@code false} if absent
     */
    public boolean remove(T value) {
        Node<T> z = find(value);
        if (z == null) {
            return false;
        }
        Node<T> y = z; // the node that is physically removed or moved
        Color removedColor = y.color;
        Node<T> x; // the node that moves into y's old position (possibly nil)
        if (z.left == nil) {
            x = z.right;
            transplant(z, z.right);
        } else if (z.right == nil) {
            x = z.left;
            transplant(z, z.left);
        } else {
            y = minimum(z.right); // in-order successor; it has no left child
            removedColor = y.color;
            x = y.right;
            if (y.parent == z) {
                x.parent = y; // matters when x is nil
            } else {
                transplant(y, y.right);
                y.right = z.right;
                y.right.parent = y;
            }
            transplant(z, y);
            y.left = z.left;
            y.left.parent = y;
            y.color = z.color; // the successor takes over z's colour
        }
        if (removedColor == Color.BLACK) {
            deleteFixup(x);
        }
        size--;
        return true;
    }

    /**
     * {@code x} carries an "extra black". Loop while x is a non-root black node; w is x's sibling:
     * <ul>
     *   <li>case 1, w red: recolour and rotate at the parent so the new sibling is black;</li>
     *   <li>case 2, w black with two black children: make w red and move the extra black up;</li>
     *   <li>case 3, w black, near nephew red, far nephew black: rotate at w so the far nephew
     *       becomes red (turns it into case 4);</li>
     *   <li>case 4, w black, far nephew red: recolour, rotate at the parent, and stop.</li>
     * </ul>
     * Finally x is coloured black (absorbing the extra black if it is red or the root).
     */
    private void deleteFixup(Node<T> x) {
        while (x != root && x.color == Color.BLACK) {
            if (x == x.parent.left) {
                Node<T> w = x.parent.right;
                if (w.color == Color.RED) {
                    w.color = Color.BLACK;
                    x.parent.color = Color.RED;
                    leftRotate(x.parent);
                    w = x.parent.right;
                }
                if (w.left.color == Color.BLACK && w.right.color == Color.BLACK) {
                    w.color = Color.RED;
                    x = x.parent;
                } else {
                    if (w.right.color == Color.BLACK) {
                        w.left.color = Color.BLACK;
                        w.color = Color.RED;
                        rightRotate(w);
                        w = x.parent.right;
                    }
                    w.color = x.parent.color;
                    x.parent.color = Color.BLACK;
                    w.right.color = Color.BLACK;
                    leftRotate(x.parent);
                    x = root;
                }
            } else {
                Node<T> w = x.parent.left;
                if (w.color == Color.RED) {
                    w.color = Color.BLACK;
                    x.parent.color = Color.RED;
                    rightRotate(x.parent);
                    w = x.parent.left;
                }
                if (w.right.color == Color.BLACK && w.left.color == Color.BLACK) {
                    w.color = Color.RED;
                    x = x.parent;
                } else {
                    if (w.left.color == Color.BLACK) {
                        w.right.color = Color.BLACK;
                        w.color = Color.RED;
                        leftRotate(w);
                        w = x.parent.left;
                    }
                    w.color = x.parent.color;
                    x.parent.color = Color.BLACK;
                    w.left.color = Color.BLACK;
                    rightRotate(x.parent);
                    x = root;
                }
            }
        }
        x.color = Color.BLACK;
    }

    private Node<T> find(T value) {
        Node<T> n = root;
        while (n != nil) {
            int cmp = value.compareTo(n.value);
            if (cmp == 0) {
                return n;
            }
            n = cmp < 0 ? n.left : n.right;
        }
        return null;
    }

    // ---- queries --------------------------------------------------------------------------------

    /**
     * Whether {@code value} is in the tree. O(log n).
     *
     * @param value the value to look for
     * @return {@code true} if present
     */
    public boolean contains(T value) {
        return find(value) != null;
    }

    /**
     * Number of values. O(1).
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Nodes on the longest root-to-leaf path, {@code nil} not counted (empty tree 0). O(n).
     *
     * @return the height
     */
    public int height() {
        return height(root);
    }

    private int height(Node<T> n) {
        return n == nil ? 0 : 1 + Math.max(height(n.left), height(n.right));
    }

    /**
     * Black nodes from the root down to a {@code nil} leaf, root included and {@code nil}
     * excluded (empty tree 0, single node 1). Rule 3 makes every path give the same count, so
     * following left children is enough. O(log n).
     *
     * @return the black height of the root
     */
    public int blackHeight() {
        int count = 0;
        for (Node<T> n = root; n != nil; n = n.left) {
            if (n.color == Color.BLACK) {
                count++;
            }
        }
        return count;
    }

    /**
     * The smallest value. O(log n).
     *
     * @return the minimum
     * @throws NoSuchElementException if the tree is empty
     */
    public T min() {
        return minimum(requireRoot()).value;
    }

    /**
     * The largest value. O(log n).
     *
     * @return the maximum
     * @throws NoSuchElementException if the tree is empty
     */
    public T max() {
        Node<T> n = requireRoot();
        while (n.right != nil) {
            n = n.right;
        }
        return n.value;
    }

    /**
     * Values in ascending order. O(n).
     *
     * @return a new list
     */
    public List<T> inorder() {
        List<T> out = new ArrayList<>(size);
        inorder(root, out);
        return out;
    }

    private void inorder(Node<T> n, List<T> out) {
        if (n != nil) {
            inorder(n.left, out);
            out.add(n.value);
            inorder(n.right, out);
        }
    }

    /**
     * Values with their colours in preorder: the exact shape and colouring. O(n).
     *
     * @return a new list
     */
    public List<ColoredValue<T>> preorderColors() {
        List<ColoredValue<T>> out = new ArrayList<>(size);
        preorderColors(root, out);
        return out;
    }

    private void preorderColors(Node<T> n, List<ColoredValue<T>> out) {
        if (n != nil) {
            out.add(new ColoredValue<>(n.value, n.color));
            preorderColors(n.left, out);
            preorderColors(n.right, out);
        }
    }

    /**
     * Checks every invariant from scratch: root black, no red node with a red child, equal black
     * height on every path, strict BST order, consistent parent links, and a node count equal to
     * {@link #size()}. Always {@code true} for a correct implementation. O(n).
     *
     * @return {@code true} if all invariants hold
     */
    public boolean validate() {
        if (root.color != Color.BLACK || (root != nil && root.parent != nil)) {
            return false;
        }
        int[] count = {0};
        return check(root, null, null, count) >= 0 && count[0] == size;
    }

    /** Returns the black height below {@code n} (nil = 0), or -1 if an invariant is broken. */
    private int check(Node<T> n, T low, T high, int[] count) {
        if (n == nil) {
            return 0;
        }
        count[0]++;
        if ((low != null && n.value.compareTo(low) <= 0) || (high != null && n.value.compareTo(high) >= 0)) {
            return -1;
        }
        if (n.color == Color.RED && (n.left.color == Color.RED || n.right.color == Color.RED)) {
            return -1;
        }
        if ((n.left != nil && n.left.parent != n) || (n.right != nil && n.right.parent != n)) {
            return -1;
        }
        int left = check(n.left, low, n.value, count);
        int right = check(n.right, n.value, high, count);
        if (left < 0 || left != right) {
            return -1;
        }
        return left + (n.color == Color.BLACK ? 1 : 0);
    }

    private Node<T> requireRoot() {
        if (root == nil) {
            throw new NoSuchElementException("tree is empty");
        }
        return root;
    }
}
