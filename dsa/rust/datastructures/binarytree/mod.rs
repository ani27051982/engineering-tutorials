//! # Binary tree (plain, unordered)
//!
//! Every node has at most two children, `left` and `right`. Unlike the
//! [binary search tree](crate::datastructures::binarysearchtree), the values
//! follow no ordering rule: this lesson is about the **shape** and the ways
//! to walk it.
//!
//! * **Depth-first** traversals visit a node and its two subtrees in one of
//!   three orders: preorder (node, left, right), inorder (left, node, right)
//!   and postorder (left, right, node). Each is written twice: recursively,
//!   and iteratively with an explicit stack (the call stack made visible).
//! * **Breadth-first** (level order) visits the tree level by level with a
//!   queue.
//! * `height`, `len`, `mirror` and the lowest common ancestor are short
//!   recursive functions built on the same patterns.
//!
//! ## Building a tree from a level-order list
//!
//! Trees are written as LeetCode-style level-order lists with gaps:
//! `[1, None, 2, 3]` is 1 with a right child 2 whose left child is 3. Entry
//! 0 is the root. Then the nodes created so far are taken in FIFO order and
//! each takes the next two entries as its left and right child (`None` = no
//! child). A `None` is not a node, so it takes no entries: that is why 3
//! becomes the child of 2. Missing entries at the end count as `None`, and
//! anything left over once no node is waiting for children must be `None`
//! (otherwise that value would have no parent: an error).
//!
//! | Operation | Time | Extra space |
//! |---|---|---|
//! | build, `to_level_order`, `level_order` | O(n) | O(w), w = widest level |
//! | `len`, `height`, traversals, `mirror`, `lca` | O(n) | O(h), h = height |
//!
//! Recursive walks use one stack frame per level, so a degenerate tree
//! (a long chain) needs a deep stack; the iterative traversals and `Drop`
//! use heap-allocated stacks instead.
//!
//! Author: Animesh Kumar Dubey

use std::collections::VecDeque;
use std::fmt;

/// An owned link to a subtree; `None` is an empty subtree.
type Link<T> = Option<Box<Node<T>>>;

#[derive(Debug, Clone)]
struct Node<T> {
    value: T,
    left: Link<T>,
    right: Link<T>,
}

/// A level-order list had a value with no node left to be its parent, such
/// as `[1, None, None, 5]` or `[None, 1]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OrphanValueError {
    /// Position of the first such value in the list.
    pub index: usize,
}

impl fmt::Display for OrphanValueError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "level-order entry {} has no parent: every node before it is full or missing",
            self.index
        )
    }
}

impl std::error::Error for OrphanValueError {}

/// A plain binary tree.
///
/// ```
/// use dsa::datastructures::binarytree::BinaryTree;
///
/// //      1
/// //     / \
/// //    2   3
/// //   /
/// //  4
/// let tree = BinaryTree::from_level_order(&[Some(1), Some(2), Some(3), Some(4)]).unwrap();
/// assert_eq!(tree.preorder(), vec![1, 2, 4, 3]);
/// assert_eq!(tree.inorder(), vec![4, 2, 1, 3]);
/// assert_eq!(tree.postorder_iterative(), vec![4, 2, 3, 1]);
/// assert_eq!(tree.level_order(), vec![vec![1], vec![2, 3], vec![4]]);
/// assert_eq!(tree.height(), 3);
/// assert_eq!(tree.lca(&4, &3), Some(&1));
/// ```
#[derive(Debug, Clone)]
pub struct BinaryTree<T> {
    root: Link<T>,
}

impl<T> Default for BinaryTree<T> {
    fn default() -> Self {
        Self { root: None }
    }
}

impl<T: Clone> BinaryTree<T> {
    /// Builds a tree from a level-order list with gaps (see the module
    /// docs). An empty list or a `None` root gives the empty tree. O(n).
    ///
    /// The FIFO assignment is done on indices first (node `k` is the `k`-th
    /// value created), and the boxes are assembled afterwards from the last
    /// node to the first: children are always created after their parent, so
    /// both of a node's children are finished boxes by the time it is built.
    ///
    /// # Errors
    /// [`OrphanValueError`] if a value is left over with no parent.
    pub fn from_level_order(values: &[Option<T>]) -> Result<Self, OrphanValueError> {
        let orphan = |from: usize| {
            values[from..]
                .iter()
                .position(Option::is_some)
                .map(|offset| OrphanValueError {
                    index: from + offset,
                })
        };
        let Some(Some(root_value)) = values.first() else {
            // Empty list or a None root: every entry must be None.
            return match orphan(0) {
                Some(error) => Err(error),
                None => Ok(Self::default()),
            };
        };

        // Phase 1: FIFO assignment. `shape[k]` = (value, left, right) where
        // left/right are indices into `shape`.
        let mut shape: Vec<(T, Option<usize>, Option<usize>)> =
            vec![(root_value.clone(), None, None)];
        let mut waiting = 0; // next node (index into shape) that takes children
        let mut next = 1; // next entry of `values` to consume
        while waiting < shape.len() && next < values.len() {
            for side in 0..2 {
                if let Some(Some(value)) = values.get(next) {
                    shape.push((value.clone(), None, None));
                    let child = shape.len() - 1;
                    if side == 0 {
                        shape[waiting].1 = Some(child);
                    } else {
                        shape[waiting].2 = Some(child);
                    }
                }
                next += 1;
            }
            waiting += 1;
        }
        if let Some(error) = orphan(next.min(values.len())) {
            return Err(error);
        }

        // Phase 2: assemble boxes from the last node back to the root.
        let mut built: Vec<Link<T>> = (0..shape.len()).map(|_| None).collect();
        for (k, (value, left, right)) in shape.into_iter().enumerate().rev() {
            let left = left.and_then(|c| built[c].take());
            let right = right.and_then(|c| built[c].take());
            built[k] = Some(Box::new(Node { value, left, right }));
        }
        Ok(Self {
            root: built.swap_remove(0),
        })
    }

    /// The inverse of [`from_level_order`](Self::from_level_order):
    /// breadth-first, a value for every node and a `None` for every missing
    /// child of a node, then trailing `None`s removed. Empty tree: `[]`.
    /// O(n).
    pub fn to_level_order(&self) -> Vec<Option<T>> {
        let mut out = Vec::new();
        let mut queue: VecDeque<Option<&Node<T>>> = VecDeque::new();
        if let Some(root) = self.root.as_deref() {
            queue.push_back(Some(root));
        }
        while let Some(entry) = queue.pop_front() {
            match entry {
                None => out.push(None),
                Some(node) => {
                    out.push(Some(node.value.clone()));
                    queue.push_back(node.left.as_deref());
                    queue.push_back(node.right.as_deref());
                }
            }
        }
        while out.last().is_some_and(Option::is_none) {
            out.pop();
        }
        out
    }

    /// Values in preorder (node, left, right), recursively. O(n).
    pub fn preorder(&self) -> Vec<T> {
        fn walk<T: Clone>(link: &Link<T>, out: &mut Vec<T>) {
            if let Some(node) = link {
                out.push(node.value.clone());
                walk(&node.left, out);
                walk(&node.right, out);
            }
        }
        let mut out = Vec::new();
        walk(&self.root, &mut out);
        out
    }

    /// Values in inorder (left, node, right), recursively. O(n).
    pub fn inorder(&self) -> Vec<T> {
        fn walk<T: Clone>(link: &Link<T>, out: &mut Vec<T>) {
            if let Some(node) = link {
                walk(&node.left, out);
                out.push(node.value.clone());
                walk(&node.right, out);
            }
        }
        let mut out = Vec::new();
        walk(&self.root, &mut out);
        out
    }

    /// Values in postorder (left, right, node), recursively. O(n).
    pub fn postorder(&self) -> Vec<T> {
        fn walk<T: Clone>(link: &Link<T>, out: &mut Vec<T>) {
            if let Some(node) = link {
                walk(&node.left, out);
                walk(&node.right, out);
                out.push(node.value.clone());
            }
        }
        let mut out = Vec::new();
        walk(&self.root, &mut out);
        out
    }

    /// Preorder with an explicit stack. Pop a node, emit it, push its right
    /// child and then its left child, so the left one is popped first.
    /// O(n) time, O(h) stack.
    pub fn preorder_iterative(&self) -> Vec<T> {
        let mut out = Vec::new();
        let mut stack: Vec<&Node<T>> = self.root.as_deref().into_iter().collect();
        while let Some(node) = stack.pop() {
            out.push(node.value.clone());
            stack.extend(node.right.as_deref());
            stack.extend(node.left.as_deref());
        }
        out
    }

    /// Inorder with an explicit stack: go left as far as possible remembering
    /// the path, emit the node at the top, then do the same from its right
    /// child. O(n) time, O(h) stack.
    pub fn inorder_iterative(&self) -> Vec<T> {
        let mut out = Vec::new();
        let mut stack: Vec<&Node<T>> = Vec::new();
        let mut cursor = self.root.as_deref();
        loop {
            while let Some(node) = cursor {
                stack.push(node);
                cursor = node.left.as_deref();
            }
            let Some(node) = stack.pop() else { break };
            out.push(node.value.clone());
            cursor = node.right.as_deref();
        }
        out
    }

    /// Postorder with one explicit stack and a "last emitted" marker: the
    /// node on top of the stack is emitted only once its right subtree is
    /// done, that is when it has no right child or the right child was the
    /// last node emitted. Emitting it as soon as the left side is done is
    /// the classic bug (it puts the parent before its right subtree).
    /// O(n) time, O(h) stack.
    pub fn postorder_iterative(&self) -> Vec<T> {
        let mut out = Vec::new();
        let mut stack: Vec<&Node<T>> = Vec::new();
        let mut cursor = self.root.as_deref();
        let mut last: Option<&Node<T>> = None;
        while cursor.is_some() || !stack.is_empty() {
            if let Some(node) = cursor {
                stack.push(node);
                cursor = node.left.as_deref();
                continue;
            }
            let Some(&top) = stack.last() else { break };
            // Compare node identities (addresses), not values: values may repeat.
            let right_done = match (top.right.as_deref(), last) {
                (None, _) => true,
                (Some(right), Some(done)) => std::ptr::eq(right, done),
                (Some(_), None) => false,
            };
            if right_done {
                out.push(top.value.clone());
                last = Some(top);
                stack.pop();
            } else {
                cursor = top.right.as_deref();
            }
        }
        out
    }

    /// Values level by level, top down, each level left to right:
    /// `[[1], [2, 3], [4]]`. Empty tree: `[]`. O(n).
    pub fn level_order(&self) -> Vec<Vec<T>> {
        let mut levels = Vec::new();
        let mut current: Vec<&Node<T>> = self.root.as_deref().into_iter().collect();
        while !current.is_empty() {
            levels.push(current.iter().map(|n| n.value.clone()).collect());
            current = current
                .iter()
                .flat_map(|n| [n.left.as_deref(), n.right.as_deref()])
                .flatten()
                .collect();
        }
        levels
    }
}

impl<T> BinaryTree<T> {
    /// Creates an empty tree. O(1).
    pub fn new() -> Self {
        Self::default()
    }

    /// Number of nodes. O(n): a tree built once and never resized does not
    /// need a counter, and counting shows the recursive pattern.
    /// (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        fn count<T>(link: &Link<T>) -> usize {
            link.as_ref()
                .map_or(0, |n| 1 + count(&n.left) + count(&n.right))
        }
        count(&self.root)
    }

    /// `true` when the tree has no nodes. O(1).
    pub fn is_empty(&self) -> bool {
        self.root.is_none()
    }

    /// Nodes on the longest root-to-leaf path: empty 0, a single node 1
    /// (the same convention as the BST lesson). O(n).
    pub fn height(&self) -> usize {
        fn height<T>(link: &Link<T>) -> usize {
            link.as_ref()
                .map_or(0, |n| 1 + height(&n.left).max(height(&n.right)))
        }
        height(&self.root)
    }

    /// Swaps the left and right child of every node, in place. Doing it
    /// twice restores the tree. O(n).
    pub fn mirror(&mut self) {
        fn flip<T>(link: &mut Link<T>) {
            if let Some(node) = link {
                std::mem::swap(&mut node.left, &mut node.right);
                flip(&mut node.left);
                flip(&mut node.right);
            }
        }
        flip(&mut self.root);
    }
}

impl<T: PartialEq> BinaryTree<T> {
    /// The lowest common ancestor of the nodes holding `a` and `b`: the
    /// deepest node that has both in its subtree. A node is its own
    /// ancestor, so `lca(x, x) == x` and `lca(parent, child) == parent`.
    /// O(n).
    ///
    /// Method: record the root-to-node path of each value (its first
    /// occurrence in preorder) and return the last node the two paths share.
    /// Returns `None` if either value is missing. (The well-known one-pass
    /// recursion returns the one node it found instead, which is wrong when
    /// the other value is absent.) The fixtures call `None` an error.
    pub fn lca(&self, a: &T, b: &T) -> Option<&T> {
        let path_a = self.path_to(a)?;
        let path_b = self.path_to(b)?;
        path_a
            .iter()
            .zip(&path_b)
            .take_while(|(x, y)| std::ptr::eq(**x, **y))
            .last()
            .map(|(node, _)| &node.value)
    }

    /// Nodes from the root to the first preorder occurrence of `target`.
    fn path_to(&self, target: &T) -> Option<Vec<&Node<T>>> {
        fn walk<'a, T: PartialEq>(
            link: &'a Link<T>,
            target: &T,
            path: &mut Vec<&'a Node<T>>,
        ) -> bool {
            let Some(node) = link.as_deref() else {
                return false;
            };
            path.push(node);
            if node.value == *target
                || walk(&node.left, target, path)
                || walk(&node.right, target, path)
            {
                return true;
            }
            path.pop();
            false
        }
        let mut path = Vec::new();
        walk(&self.root, target, &mut path).then_some(path)
    }
}

impl<T> Drop for BinaryTree<T> {
    /// Frees the nodes with an explicit stack. The derived drop of nested
    /// boxes recurses once per level and could overflow on a long chain.
    fn drop(&mut self) {
        let mut stack: Vec<Box<Node<T>>> = self.root.take().into_iter().collect();
        while let Some(mut node) = stack.pop() {
            stack.extend(node.left.take());
            stack.extend(node.right.take());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tree(values: &[Option<i32>]) -> BinaryTree<i32> {
        BinaryTree::from_level_order(values).expect("valid level order")
    }

    /// `[3, 5, 1, 6, 2, 0, 8, null, null, 7, 4]`, the classic LCA example.
    fn classic() -> BinaryTree<i32> {
        let n = None;
        tree(&[
            Some(3),
            Some(5),
            Some(1),
            Some(6),
            Some(2),
            Some(0),
            Some(8),
            n,
            n,
            Some(7),
            Some(4),
        ])
    }

    #[test]
    fn empty_tree() {
        let t: BinaryTree<i32> = BinaryTree::new();
        assert!(t.is_empty());
        assert_eq!((t.len(), t.height()), (0, 0));
        assert!(t.preorder().is_empty() && t.inorder_iterative().is_empty());
        assert!(t.postorder_iterative().is_empty() && t.level_order().is_empty());
        assert!(t.to_level_order().is_empty());
        assert_eq!(t.lca(&1, &1), None);
        assert!(tree(&[None, None]).is_empty());
    }

    #[test]
    fn null_nodes_take_no_children() {
        let t = tree(&[Some(1), None, Some(2), Some(3)]);
        assert_eq!(t.preorder(), vec![1, 2, 3]);
        assert_eq!(t.inorder(), vec![1, 3, 2]);
        assert_eq!(t.to_level_order(), vec![Some(1), None, Some(2), Some(3)]);
    }

    #[test]
    fn leftover_values_are_errors() {
        let err = BinaryTree::from_level_order(&[Some(1), None, None, Some(5)]).unwrap_err();
        assert_eq!(err, OrphanValueError { index: 3 });
        assert!(BinaryTree::from_level_order(&[None, Some(1)]).is_err());
        assert!(
            BinaryTree::from_level_order(&[Some(1), None, Some(2), None, None, Some(3)]).is_err()
        );
        // Trailing Nones are fine and trimmed on the way out.
        let t = tree(&[Some(1), Some(2), Some(3), None, None, None, None]);
        assert_eq!(t.to_level_order(), vec![Some(1), Some(2), Some(3)]);
    }

    #[test]
    fn iterative_traversals_match_recursive_ones() {
        let t = classic();
        assert_eq!(t.preorder(), vec![3, 5, 6, 2, 7, 4, 1, 0, 8]);
        assert_eq!(t.inorder(), vec![6, 5, 7, 2, 4, 3, 0, 1, 8]);
        assert_eq!(t.postorder(), vec![6, 7, 4, 2, 5, 0, 8, 1, 3]);
        assert_eq!(t.preorder_iterative(), t.preorder());
        assert_eq!(t.inorder_iterative(), t.inorder());
        assert_eq!(t.postorder_iterative(), t.postorder());
    }

    #[test]
    fn postorder_iterative_with_duplicate_values() {
        let t = tree(&[Some(2), Some(2), Some(2), None, Some(2), Some(2)]);
        assert_eq!(t.postorder_iterative(), t.postorder());
        assert_eq!(t.len(), 5);
    }

    #[test]
    fn height_len_and_levels() {
        let t = classic();
        assert_eq!(t.len(), 9);
        assert_eq!(t.height(), 4);
        assert_eq!(
            t.level_order(),
            vec![vec![3], vec![5, 1], vec![6, 2, 0, 8], vec![7, 4]]
        );
    }

    #[test]
    fn lowest_common_ancestor() {
        let t = classic();
        assert_eq!(t.lca(&5, &1), Some(&3));
        assert_eq!(t.lca(&7, &4), Some(&2));
        assert_eq!(t.lca(&5, &4), Some(&5));
        assert_eq!(t.lca(&6, &6), Some(&6));
        assert_eq!(
            t.lca(&5, &42),
            None,
            "a missing value is not the other node"
        );
    }

    #[test]
    fn mirror_twice_restores() {
        let mut t = classic();
        t.mirror();
        assert_eq!(t.preorder(), vec![3, 1, 8, 0, 5, 2, 4, 7, 6]);
        t.mirror();
        assert_eq!(t.to_level_order(), classic().to_level_order());
    }

    #[test]
    fn round_trip_through_level_order() {
        let input = [
            Some(5),
            Some(4),
            Some(8),
            Some(11),
            None,
            Some(13),
            Some(4),
            Some(7),
            Some(2),
            None,
            None,
            None,
            Some(1),
        ];
        assert_eq!(tree(&input).to_level_order(), input.to_vec());
    }
}
