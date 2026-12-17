package datastructures.binarysearchtree;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * An unbalanced binary search tree (BST) that stores each value at most once.
 *
 * <p>BST property (the invariant every method relies on): for every node, all values in its
 * left subtree are smaller and all values in its right subtree are larger. That lets search,
 * insert and remove follow a single root-to-leaf path, so they cost O(h) where h is the height.
 *
 * <p>"Unbalanced" means nothing keeps h small. Random inserts give h = O(log n) on average,
 * but inserting already sorted values builds a chain where h = n (see the regression tests).
 * Self-balancing trees (AVL, red-black; {@link java.util.TreeMap} in Java) guarantee
 * O(log n).
 *
 * <p>Complexity: insert, contains, remove, min, max O(h); height, inorder, preorder O(n);
 * size O(1). The recursive methods use O(h) call-stack space.
 *
 * @param <T> value type; must be mutually comparable and non-null
 *
 * @author Animesh Kumar Dubey
 */
public final class BinarySearchTree<T extends Comparable<? super T>> {

    /** A tree node. {@code value} is mutable because two-child removal overwrites it. */
    private static final class Node<T> {
        T value;
        Node<T> left;
        Node<T> right;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> root;
    private int size;

    /** Creates an empty tree. */
    public BinarySearchTree() {
    }

    /**
     * Inserts {@code value} unless it is already present. O(h).
     *
     * @param value the value to insert, not null
     * @return {@code true} if inserted, {@code false} if it was a duplicate
     * @throws NullPointerException if {@code value} is null
     */
    public boolean insert(T value) {
        Objects.requireNonNull(value, "value");
        if (root == null) {
            root = new Node<>(value);
            size = 1;
            return true;
        }
        Node<T> node = root;
        while (true) {
            int cmp = value.compareTo(node.value);
            if (cmp == 0) {
                return false; // duplicates are rejected, the tree is a set
            }
            if (cmp < 0) {
                if (node.left == null) {
                    node.left = new Node<>(value);
                    size++;
                    return true;
                }
                node = node.left;
            } else {
                if (node.right == null) {
                    node.right = new Node<>(value);
                    size++;
                    return true;
                }
                node = node.right;
            }
        }
    }

    /**
     * Whether {@code value} is in the tree. O(h).
     *
     * @param value the value to look for, not null
     * @return {@code true} if present
     */
    public boolean contains(T value) {
        Objects.requireNonNull(value, "value");
        Node<T> node = root;
        while (node != null) {
            int cmp = value.compareTo(node.value);
            if (cmp == 0) {
                return true;
            }
            node = cmp < 0 ? node.left : node.right;
        }
        return false;
    }

    /**
     * Removes {@code value} if present. O(h).
     *
     * <p>Three cases: a leaf is simply unlinked; a node with one child is replaced by that
     * child; a node with two children takes the value of its <em>in-order successor</em> (the
     * smallest value in its right subtree), and that successor, which has no left child, is
     * then removed from the right subtree. Copying the successor keeps the BST property because
     * it is larger than everything on the left and smaller than everything else on the right.
     *
     * @param value the value to remove, not null
     * @return {@code true} if a value was removed
     */
    public boolean remove(T value) {
        Objects.requireNonNull(value, "value");
        int before = size;
        root = remove(root, value);
        return size < before;
    }

    /** Removes {@code value} from the subtree at {@code node}; returns the new subtree root. */
    private Node<T> remove(Node<T> node, T value) {
        if (node == null) {
            return null; // not found
        }
        int cmp = value.compareTo(node.value);
        if (cmp < 0) {
            node.left = remove(node.left, value);
            return node;
        }
        if (cmp > 0) {
            node.right = remove(node.right, value);
            return node;
        }
        if (node.left == null) {
            size--;
            return node.right; // leaf or right child only
        }
        if (node.right == null) {
            size--;
            return node.left; // left child only
        }
        Node<T> successor = node.right;
        while (successor.left != null) {
            successor = successor.left;
        }
        node.value = successor.value;
        node.right = remove(node.right, successor.value); // decrements size exactly once
        return node;
    }

    /**
     * Smallest value: the leftmost node. O(h).
     *
     * @return the minimum
     * @throws NoSuchElementException if the tree is empty
     */
    public T min() {
        if (root == null) {
            throw new NoSuchElementException("min of an empty tree");
        }
        Node<T> node = root;
        while (node.left != null) {
            node = node.left;
        }
        return node.value;
    }

    /**
     * Largest value: the rightmost node. O(h).
     *
     * @return the maximum
     * @throws NoSuchElementException if the tree is empty
     */
    public T max() {
        if (root == null) {
            throw new NoSuchElementException("max of an empty tree");
        }
        Node<T> node = root;
        while (node.right != null) {
            node = node.right;
        }
        return node.value;
    }

    /**
     * Number of nodes on the longest root-to-leaf path; an empty tree has height 0 and a
     * single node has height 1. O(n).
     *
     * @return the height
     */
    public int height() {
        return height(root);
    }

    private int height(Node<T> node) {
        return node == null ? 0 : 1 + Math.max(height(node.left), height(node.right));
    }

    /**
     * Number of values stored. O(1).
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Whether the tree has no values.
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return size == 0;
    }

    /**
     * In-order traversal (left, node, right). By the BST property this lists the values in
     * ascending order. O(n).
     *
     * @return a new list of all values, ascending
     */
    public List<T> inorder() {
        List<T> out = new ArrayList<>(size);
        inorder(root, out);
        return out;
    }

    private void inorder(Node<T> node, List<T> out) {
        if (node != null) {
            inorder(node.left, out);
            out.add(node.value);
            inorder(node.right, out);
        }
    }

    /**
     * Pre-order traversal (node, left, right). Re-inserting the result into an empty tree
     * rebuilds exactly the same shape, which is why it is used to serialise trees. O(n).
     *
     * @return a new list of all values in pre-order
     */
    public List<T> preorder() {
        List<T> out = new ArrayList<>(size);
        preorder(root, out);
        return out;
    }

    private void preorder(Node<T> node, List<T> out) {
        if (node != null) {
            out.add(node.value);
            preorder(node.left, out);
            preorder(node.right, out);
        }
    }

    /**
     * Demo of the binary search tree: inserts, lookups, the three delete cases (leaf, one child,
     * two children), traversals, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.binarysearchtree.BinarySearchTree}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Binary search tree ==");
        BinarySearchTree<Integer> t = new BinarySearchTree<>();
        for (int v : new int[] {50, 30, 70, 20, 40, 60, 80, 65}) {
            t.insert(v);
        }
        System.out.println("insert 50, 30, 70, 20, 40, 60, 80, 65 -> inorder " + t.inorder() + " (always sorted)");
        System.out.println("preorder -> " + t.preorder() + ", size " + t.size() + ", height " + t.height());
        System.out.println("insert(40) again -> " + t.insert(40) + " (duplicates are ignored)");
        System.out.println("contains(60) -> " + t.contains(60) + ", contains(65) -> " + t.contains(65) + ", contains(10) -> " + t.contains(10));
        System.out.println("min -> " + t.min() + ", max -> " + t.max());
        System.out.println("remove(20) (leaf) -> " + t.remove(20) + ", inorder " + t.inorder());
        System.out.println("remove(60) (one child) -> " + t.remove(60) + ", inorder " + t.inorder());
        // Two children: the node takes the value of its in-order successor (smallest on the right).
        System.out.println("remove(50) (two children, the root) -> " + t.remove(50) + ", preorder " + t.preorder());
        System.out.println("remove(99) -> " + t.remove(99) + " (not present)");
        // Edge case: sorted input degenerates into a linked list, which is why balanced trees exist.
        BinarySearchTree<Integer> chain = new BinarySearchTree<>();
        for (int v = 1; v <= 5; v++) {
            chain.insert(v);
        }
        System.out.println("insert 1..5 in order -> height " + chain.height() + " (a chain, O(n) lookups)");
        try {
            new BinarySearchTree<Integer>().min();
        } catch (NoSuchElementException e) {
            System.out.println("min() of an empty tree -> error: " + e.getMessage());
        }
    }
}
