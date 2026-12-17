package datastructures.balancedtree;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * An AVL tree: a binary search tree that rebalances itself so that, at every node, the heights of
 * the two subtrees differ by at most one. That keeps the height below about
 * {@code 1.44 * log2(n + 2)}, so search, insert and remove are O(log n) even for sorted input,
 * where the plain binary search tree lesson degrades into a linked list.
 *
 * <p>Every node stores its height (leaf = 1, missing child = 0), and
 * {@code balance(n) = height(n.left) - height(n.right)}. Insert and remove are recursive; on the
 * way back up, every node on the path recomputes its height and is rebalanced:
 * <ul>
 *   <li>{@code balance > 1} (left-heavy): if the left child leans right ({@code balance < 0}),
 *       rotate it left first (the LR case becomes LL); then rotate the node right.</li>
 *   <li>{@code balance < -1} (right-heavy): mirror image (RL first becomes RR, then rotate
 *       left).</li>
 * </ul>
 * A child with balance 0 (only possible after a removal) gets a SINGLE rotation; a double
 * rotation there would leave the tree unbalanced the other way.
 *
 * <p>Invariants: strict BST order (no duplicates); every stored height is correct; every
 * {@code |balance| <= 1}. {@link #validate()} checks all three.
 *
 * <p>Complexity: insert, remove, contains, min, max O(log n); inorder, preorder, validate O(n);
 * size and height O(1). Space O(n), recursion O(log n).
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class AvlTree<T extends Comparable<? super T>> {

    /** A node that caches the height of its subtree. */
    private static final class Node<T> {
        T value;
        int height = 1;
        Node<T> left;
        Node<T> right;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> root;
    private int size;
    private boolean changed; // set by the recursive insert/remove

    /** Creates an empty tree. */
    public AvlTree() {
    }

    /**
     * Inserts {@code value}, then rebalances the path back to the root. O(log n).
     *
     * @param value the value to add
     * @return {@code true} if added, {@code false} if it was already present
     */
    public boolean insert(T value) {
        changed = false;
        root = insert(root, value);
        if (changed) {
            size++;
        }
        return changed;
    }

    private Node<T> insert(Node<T> n, T value) {
        if (n == null) {
            changed = true;
            return new Node<>(value);
        }
        int cmp = value.compareTo(n.value);
        if (cmp == 0) {
            return n; // duplicate: nothing changes below, so nothing needs rebalancing
        }
        if (cmp < 0) {
            n.left = insert(n.left, value);
        } else {
            n.right = insert(n.right, value);
        }
        return rebalance(n);
    }

    /**
     * Removes {@code value}, then rebalances the path back to the root. A node with two children
     * takes the value of its in-order SUCCESSOR (the minimum of its right subtree), which is then
     * removed from the right subtree. O(log n).
     *
     * @param value the value to remove
     * @return {@code true} if removed, {@code false} if absent
     */
    public boolean remove(T value) {
        changed = false;
        root = remove(root, value);
        if (changed) {
            size--;
        }
        return changed;
    }

    private Node<T> remove(Node<T> n, T value) {
        if (n == null) {
            return null;
        }
        int cmp = value.compareTo(n.value);
        if (cmp < 0) {
            n.left = remove(n.left, value);
        } else if (cmp > 0) {
            n.right = remove(n.right, value);
        } else {
            changed = true;
            if (n.left == null) {
                return n.right; // zero or one child: splice it out (subtree is already balanced)
            }
            if (n.right == null) {
                return n.left;
            }
            Node<T> successor = n.right;
            while (successor.left != null) {
                successor = successor.left;
            }
            n.value = successor.value;
            n.right = remove(n.right, successor.value);
        }
        return rebalance(n);
    }

    /**
     * Recomputes {@code n}'s height and fixes an imbalance of 2 with one or two rotations.
     * Returns the new root of this subtree.
     */
    private Node<T> rebalance(Node<T> n) {
        update(n);
        int balance = balance(n);
        if (balance > 1) {
            if (balance(n.left) < 0) {
                n.left = rotateLeft(n.left); // LR: straighten the zig-zag first
            }
            return rotateRight(n); // LL (also when the child is balanced: single rotation)
        }
        if (balance < -1) {
            if (balance(n.right) > 0) {
                n.right = rotateRight(n.right); // RL
            }
            return rotateLeft(n); // RR
        }
        return n;
    }

    /**
     * Right rotation at {@code y}: its left child {@code x} becomes the subtree root.
     * <pre>
     *       y            x
     *      / \          / \
     *     x   C   →    A   y
     *    / \              / \
     *   A   B            B   C
     * </pre>
     * Heights are updated bottom-up: {@code y} (now the lower node) first, then {@code x}.
     */
    private Node<T> rotateRight(Node<T> y) {
        Node<T> x = y.left;
        y.left = x.right;
        x.right = y;
        update(y);
        update(x);
        return x;
    }

    /** Mirror image of {@link #rotateRight}. */
    private Node<T> rotateLeft(Node<T> x) {
        Node<T> y = x.right;
        x.right = y.left;
        y.left = x;
        update(x);
        update(y);
        return y;
    }

    private static int height(Node<?> n) {
        return n == null ? 0 : n.height;
    }

    private static void update(Node<?> n) {
        n.height = 1 + Math.max(height(n.left), height(n.right));
    }

    private static int balance(Node<?> n) {
        return height(n.left) - height(n.right);
    }

    /**
     * Whether {@code value} is in the tree. O(log n).
     *
     * @param value the value to look for
     * @return {@code true} if present
     */
    public boolean contains(T value) {
        Node<T> n = root;
        while (n != null) {
            int cmp = value.compareTo(n.value);
            if (cmp == 0) {
                return true;
            }
            n = cmp < 0 ? n.left : n.right;
        }
        return false;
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
     * Nodes on the longest root-to-leaf path (empty tree 0); read from the root's cache. O(1).
     *
     * @return the height
     */
    public int height() {
        return height(root);
    }

    /**
     * The smallest value. O(log n).
     *
     * @return the minimum
     * @throws NoSuchElementException if the tree is empty
     */
    public T min() {
        Node<T> n = requireRoot();
        while (n.left != null) {
            n = n.left;
        }
        return n.value;
    }

    /**
     * The largest value. O(log n).
     *
     * @return the maximum
     * @throws NoSuchElementException if the tree is empty
     */
    public T max() {
        Node<T> n = requireRoot();
        while (n.right != null) {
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

    private static <T> void inorder(Node<T> n, List<T> out) {
        if (n != null) {
            inorder(n.left, out);
            out.add(n.value);
            inorder(n.right, out);
        }
    }

    /**
     * Values in preorder (node, left, right); this reveals the exact shape. O(n).
     *
     * @return a new list
     */
    public List<T> preorder() {
        List<T> out = new ArrayList<>(size);
        preorder(root, out);
        return out;
    }

    private static <T> void preorder(Node<T> n, List<T> out) {
        if (n != null) {
            out.add(n.value);
            preorder(n.left, out);
            preorder(n.right, out);
        }
    }

    /**
     * Checks every AVL invariant from scratch: strict BST order, every cached height correct,
     * every {@code |balance| <= 1}, and the node count equal to {@link #size()}. Always
     * {@code true} for a correct implementation; the tests call it after every change. O(n).
     *
     * @return {@code true} if all invariants hold
     */
    public boolean validate() {
        int[] count = {0};
        return check(root, null, null, count) >= 0 && count[0] == size;
    }

    /** Returns the true height of {@code n}'s subtree, or -1 if an invariant is broken. */
    private int check(Node<T> n, T low, T high, int[] count) {
        if (n == null) {
            return 0;
        }
        count[0]++;
        if ((low != null && n.value.compareTo(low) <= 0) || (high != null && n.value.compareTo(high) >= 0)) {
            return -1;
        }
        int left = check(n.left, low, n.value, count);
        int right = check(n.right, n.value, high, count);
        if (left < 0 || right < 0 || Math.abs(left - right) > 1) {
            return -1;
        }
        int h = 1 + Math.max(left, right);
        return n.height == h ? h : -1;
    }

    private Node<T> requireRoot() {
        if (root == null) {
            throw new NoSuchElementException("tree is empty");
        }
        return root;
    }

    /**
     * Demo of both balanced trees in this lesson: sorted inserts that would make a plain BST a
     * linked list stay shallow in the AVL tree and the red-black tree. Also shows remove,
     * min/max, the colour listing, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.balancedtree.AvlTree}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== AVL tree ==");
        AvlTree<Integer> avl = new AvlTree<>();
        // Sorted input is the worst case for an unbalanced BST; rotations keep the height at log2(n).
        for (int v = 1; v <= 7; v++) {
            avl.insert(v);
        }
        System.out.println("insert 1..7 (sorted) -> inorder " + avl.inorder() + ", height " + avl.height() + " (a plain BST would be 7)");
        System.out.println("preorder -> " + avl.preorder() + " (4 became the root)");
        System.out.println("insert(4) again -> " + avl.insert(4) + " (duplicates are ignored)");
        System.out.println("contains(5) -> " + avl.contains(5) + ", contains(9) -> " + avl.contains(9));
        System.out.println("min -> " + avl.min() + ", max -> " + avl.max());
        System.out.println("remove(4) -> " + avl.remove(4) + ", preorder " + avl.preorder() + ", size " + avl.size());
        System.out.println("remove(42) -> " + avl.remove(42) + " (not present)");
        System.out.println("validate -> " + avl.validate());
        try {
            new AvlTree<Integer>().min();
        } catch (NoSuchElementException e) {
            System.out.println("min() of an empty tree -> error: " + e.getMessage());
        }

        System.out.println("== Red-black tree ==");
        RedBlackTree<Integer> rb = new RedBlackTree<>();
        for (int v = 1; v <= 5; v++) {
            rb.insert(v);
        }
        System.out.println("insert 1..5 -> inorder " + rb.inorder() + ", height " + rb.height() + ", black height " + rb.blackHeight());
        System.out.println("preorder with colours -> " + colours(rb.preorderColors()));
        // Removing a black node is the hard case: the fix-up recolours and rotates to restore the
        // equal-black-height rule.
        System.out.println("remove(1) -> " + rb.remove(1) + ", now " + colours(rb.preorderColors()));
        System.out.println("min -> " + rb.min() + ", max -> " + rb.max() + ", validate -> " + rb.validate());
        // Edge case: an empty tree has height 0 and is trivially valid.
        RedBlackTree<Integer> empty = new RedBlackTree<>();
        System.out.println("empty tree -> height " + empty.height() + ", validate " + empty.validate());
        try {
            empty.max();
        } catch (NoSuchElementException e) {
            System.out.println("max() of an empty tree -> error: " + e.getMessage());
        }
    }

    /** Formats a red-black colour listing as {@code [2B, 1B, ...]} like the README. */
    private static String colours(List<RedBlackTree.ColoredValue<Integer>> values) {
        List<String> out = new ArrayList<>();
        for (RedBlackTree.ColoredValue<Integer> cv : values) {
            out.add(cv.value() + cv.color().symbol());
        }
        return out.toString();
    }
}
