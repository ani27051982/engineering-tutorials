package datastructures.binarytree;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A plain binary tree (NOT ordered: unlike a binary search tree, values may sit anywhere), built
 * from a LeetCode-style level-order list such as {@code [1, 2, 3, null, 4]}.
 *
 * <p>This lesson is about walking trees: the three depth-first orders, each written twice
 * (recursively, and iteratively with an explicit stack, which is what the recursion does behind
 * the scenes), breadth-first level order, height, size, mirroring, and the lowest common
 * ancestor.
 *
 * <p><b>Level-order format.</b> Entry 0 is the root ({@code []} or a {@code null} root is the
 * empty tree). Then the created nodes are taken in FIFO order and each takes the next two entries
 * as its left and right child; {@code null} means "no child". A {@code null} never gets children,
 * so {@code [1, null, 2, 3]} puts 3 under 2. Missing trailing entries count as {@code null}.
 * Entries left over once no node is waiting for children must all be {@code null}: a value there
 * would have no parent, so {@code [1, null, null, 5]} is rejected.
 *
 * <p>Complexity: every operation O(n) time; recursive and stack-based walks use O(h) extra space
 * (h = height, n in the worst case of a path-shaped tree); level order uses O(w) (w = widest
 * level). The recursive methods can overflow the call stack on very deep trees (tens of
 * thousands of levels); the iterative ones cannot.
 *
 * @param <T> value type; values may repeat but must not be {@code null}
 *
 * @author Animesh Kumar Dubey
 */
public final class BinaryTree<T> {

    /** A node with two optional children. */
    private static final class Node<T> {
        final T value;
        Node<T> left;
        Node<T> right;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> root;

    /**
     * Builds the tree described by {@code levelOrder} (see the class comment). O(n).
     *
     * @param levelOrder values in level order, {@code null} for a missing child
     * @throws IllegalArgumentException if a non-null entry would have no parent
     */
    public BinaryTree(List<? extends T> levelOrder) {
        root = build(levelOrder);
    }

    private static <T> Node<T> build(List<? extends T> values) {
        if (values.isEmpty() || values.get(0) == null) {
            requireAllNull(values, 0);
            return null;
        }
        Node<T> root = new Node<>(values.get(0));
        Deque<Node<T>> waiting = new ArrayDeque<>(); // nodes that still need their two children
        waiting.add(root);
        int i = 1;
        while (!waiting.isEmpty() && i < values.size()) {
            Node<T> node = waiting.poll();
            if (i < values.size() && values.get(i) != null) {
                node.left = new Node<>(values.get(i));
                waiting.add(node.left);
            }
            i++;
            if (i < values.size() && values.get(i) != null) {
                node.right = new Node<>(values.get(i));
                waiting.add(node.right);
            }
            i++;
        }
        requireAllNull(values, i);
        return root;
    }

    private static void requireAllNull(List<?> values, int from) {
        for (int j = from; j < values.size(); j++) {
            if (values.get(j) != null) {
                throw new IllegalArgumentException(
                        "entry " + j + " (" + values.get(j) + ") has no parent in " + values);
            }
        }
    }

    /**
     * Number of nodes. O(n).
     *
     * @return the size
     */
    public int size() {
        return size(root);
    }

    private static int size(Node<?> n) {
        return n == null ? 0 : 1 + size(n.left) + size(n.right);
    }

    /**
     * Number of NODES on the longest root-to-leaf path: empty tree 0, single node 1 (the same
     * convention as the binary search tree lesson). O(n).
     *
     * @return the height
     */
    public int height() {
        return height(root);
    }

    private static int height(Node<?> n) {
        return n == null ? 0 : 1 + Math.max(height(n.left), height(n.right));
    }

    /**
     * Node, left subtree, right subtree (recursive). O(n).
     *
     * @return the values in preorder
     */
    public List<T> preorder() {
        List<T> out = new ArrayList<>();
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
     * Left subtree, node, right subtree (recursive). O(n).
     *
     * @return the values in inorder
     */
    public List<T> inorder() {
        List<T> out = new ArrayList<>();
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
     * Left subtree, right subtree, node (recursive). O(n).
     *
     * @return the values in postorder
     */
    public List<T> postorder() {
        List<T> out = new ArrayList<>();
        postorder(root, out);
        return out;
    }

    private static <T> void postorder(Node<T> n, List<T> out) {
        if (n != null) {
            postorder(n.left, out);
            postorder(n.right, out);
            out.add(n.value);
        }
    }

    /**
     * Preorder with an explicit stack: pop a node, emit it, push its RIGHT child first so the
     * left child is popped (visited) first. O(n) time, O(h) stack.
     *
     * @return the same list as {@link #preorder()}
     */
    public List<T> preorderIterative() {
        List<T> out = new ArrayList<>();
        Deque<Node<T>> stack = new ArrayDeque<>();
        if (root != null) {
            stack.push(root);
        }
        while (!stack.isEmpty()) {
            Node<T> n = stack.pop();
            out.add(n.value);
            if (n.right != null) {
                stack.push(n.right);
            }
            if (n.left != null) {
                stack.push(n.left);
            }
        }
        return out;
    }

    /**
     * Inorder with an explicit stack: go left as far as possible remembering the path, then pop
     * a node, emit it, and continue with its right subtree. O(n) time, O(h) stack.
     *
     * @return the same list as {@link #inorder()}
     */
    public List<T> inorderIterative() {
        List<T> out = new ArrayList<>();
        Deque<Node<T>> stack = new ArrayDeque<>();
        Node<T> n = root;
        while (n != null || !stack.isEmpty()) {
            while (n != null) {
                stack.push(n);
                n = n.left;
            }
            n = stack.pop();
            out.add(n.value);
            n = n.right;
        }
        return out;
    }

    /**
     * Postorder with one stack and a "last emitted" pointer: the node on top of the stack is
     * emitted only once its right subtree is finished, i.e. it has no right child or that child
     * was the last node emitted. Emitting a node as soon as its left subtree is done would put
     * the parent before its right subtree. O(n) time, O(h) stack.
     *
     * @return the same list as {@link #postorder()}
     */
    public List<T> postorderIterative() {
        List<T> out = new ArrayList<>();
        Deque<Node<T>> stack = new ArrayDeque<>();
        Node<T> n = root;
        Node<T> lastEmitted = null;
        while (n != null || !stack.isEmpty()) {
            if (n != null) {
                stack.push(n);
                n = n.left;
                continue;
            }
            Node<T> top = stack.peek();
            if (top.right != null && top.right != lastEmitted) {
                n = top.right; // right subtree still to do
            } else {
                out.add(top.value);
                lastEmitted = stack.pop();
            }
        }
        return out;
    }

    /**
     * Breadth-first: a list of levels, top to bottom, each left to right, e.g.
     * {@code [[1], [2, 3], [4]]}. An empty tree gives {@code []}. O(n) time, O(w) space.
     *
     * @return the levels
     */
    public List<List<T>> levelOrder() {
        List<List<T>> levels = new ArrayList<>();
        List<Node<T>> current = new ArrayList<>();
        if (root != null) {
            current.add(root);
        }
        while (!current.isEmpty()) {
            List<T> values = new ArrayList<>(current.size());
            List<Node<T>> next = new ArrayList<>();
            for (Node<T> n : current) {
                values.add(n.value);
                if (n.left != null) {
                    next.add(n.left);
                }
                if (n.right != null) {
                    next.add(n.right);
                }
            }
            levels.add(values);
            current = next;
        }
        return levels;
    }

    /**
     * Swaps the left and right child of every node, in place: the tree's mirror image. Inorder of
     * the mirror is the reverse of the original inorder. O(n).
     */
    public void mirror() {
        mirror(root);
    }

    private static void mirror(Node<?> n) {
        if (n != null) {
            swapChildren(n);
            mirror(n.left);
            mirror(n.right);
        }
    }

    private static <T> void swapChildren(Node<T> n) {
        Node<T> tmp = n.left;
        n.left = n.right;
        n.right = tmp;
    }

    /**
     * The inverse of the constructor: breadth-first, emitting each node's value and a
     * {@code null} for each missing child of an existing node, then trimming trailing
     * {@code null}s. {@code new BinaryTree<>(t.toLevelOrder())} rebuilds the same tree. O(n).
     *
     * @return the level-order list ({@code []} for the empty tree)
     */
    public List<T> toLevelOrder() {
        List<T> out = new ArrayList<>();
        List<Node<T>> queue = new ArrayList<>(); // may hold nulls, so not an ArrayDeque
        if (root != null) {
            queue.add(root);
        }
        for (int head = 0; head < queue.size(); head++) {
            Node<T> n = queue.get(head);
            if (n == null) {
                out.add(null);
                continue;
            }
            out.add(n.value);
            queue.add(n.left);
            queue.add(n.right);
        }
        while (!out.isEmpty() && out.get(out.size() - 1) == null) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    /**
     * Lowest common ancestor: the deepest node that has both values in its subtree. A node is
     * its own ancestor, so {@code lca(x, x) == x} and {@code lca(parent, child) == parent}.
     *
     * <p>Method: find the root-to-node path of each value (its FIRST occurrence in preorder,
     * which matters only with duplicate values), then walk both paths from the root while they
     * agree; the last shared node is the answer. A value that is not in the tree is an error.
     * (The popular one-pass recursion returns "the node that was found" when only one value is
     * present, silently giving a wrong answer.) O(n) time, O(h) space.
     *
     * @param a first value
     * @param b second value
     * @return the value of the lowest common ancestor
     * @throws NoSuchElementException if {@code a} or {@code b} is not in the tree
     */
    public T lca(T a, T b) {
        List<Node<T>> pathA = pathTo(a);
        List<Node<T>> pathB = pathTo(b);
        Node<T> answer = null;
        for (int i = 0; i < Math.min(pathA.size(), pathB.size()) && pathA.get(i) == pathB.get(i); i++) {
            answer = pathA.get(i);
        }
        return answer.value; // both paths start at the root, so answer is set
    }

    private List<Node<T>> pathTo(T target) {
        List<Node<T>> path = new ArrayList<>();
        if (!pathTo(root, target, path)) {
            throw new NoSuchElementException(target + " is not in the tree");
        }
        return path;
    }

    /** Preorder search that keeps the current root-to-node path in {@code path}. */
    private static <T> boolean pathTo(Node<T> n, T target, List<Node<T>> path) {
        if (n == null) {
            return false;
        }
        path.add(n);
        if (Objects.equals(n.value, target) || pathTo(n.left, target, path) || pathTo(n.right, target, path)) {
            return true;
        }
        path.remove(path.size() - 1); // dead end: backtrack
        return false;
    }

    /**
     * Demo of the binary tree: builds one from a level-order list with gaps, prints the
     * recursive and iterative traversals, level order, the lowest common ancestor and a mirror,
     * then an edge case and two caught errors.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.binarytree.BinaryTree}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Binary tree ==");
        // Arrays.asList, not List.of: null marks a missing child and List.of rejects nulls.
        List<Integer> levels = Arrays.asList(1, 2, 3, 4, 5, null, 6);
        BinaryTree<Integer> t = new BinaryTree<>(levels);
        System.out.println("build from level order " + levels + " -> size " + t.size() + ", height " + t.height());
        System.out.println("preorder  -> " + t.preorder() + " (iterative " + t.preorderIterative() + ")");
        System.out.println("inorder   -> " + t.inorder() + " (iterative " + t.inorderIterative() + ")");
        System.out.println("postorder -> " + t.postorder() + " (iterative " + t.postorderIterative() + ")");
        System.out.println("levels    -> " + t.levelOrder());
        System.out.println("lca(4, 5) -> " + t.lca(4, 5) + ", lca(4, 6) -> " + t.lca(4, 6));
        t.mirror();
        System.out.println("mirror -> level order " + t.toLevelOrder());
        // Edge case: the empty tree.
        BinaryTree<Integer> empty = new BinaryTree<>(List.of());
        System.out.println("empty tree -> size " + empty.size() + ", height " + empty.height() + ", inorder " + empty.inorder());
        try {
            t.lca(4, 42);
        } catch (NoSuchElementException e) {
            System.out.println("lca(4, 42) -> error: " + e.getMessage());
        }
        try {
            // The root's two children are both null, so nobody is left to adopt the 5.
            new BinaryTree<>(Arrays.asList(1, null, null, 5));
        } catch (IllegalArgumentException e) {
            System.out.println("build [1, null, null, 5] -> error: " + e.getMessage());
        }
    }
}
