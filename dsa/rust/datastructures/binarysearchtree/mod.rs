//! # Binary search tree (unbalanced)
//!
//! Every node's left subtree holds smaller values and its right subtree holds
//! larger ones, so a lookup discards one subtree at every step. Duplicates
//! are rejected, which keeps the ordering rule strict.
//!
//! | Operation | Average (random inserts) | Worst (sorted inserts) |
//! |---|---|---|
//! | `insert`, `contains`, `remove` | O(log n) | O(n) |
//! | `min`, `max` | O(log n) | O(n) |
//! | `height`, `inorder`, `preorder` | O(n) | O(n) |
//!
//! The worst case is real: inserting 1, 2, 3, ... builds a "tree" that is a
//! linked list leaning right. Self-balancing trees (AVL, red-black, or
//! `std::collections::BTreeMap`) fix that; this lesson stays unbalanced so the
//! core ideas are easy to see.
//!
//! ## Why the traversals are iterative
//!
//! Because the tree can be `n` levels deep, recursive traversals (and even
//! the default recursive `Drop` of nested `Box`es) can overflow the thread's
//! stack on a few thousand sorted inserts. Every walk here uses an explicit
//! `Vec` as its stack instead, and `Drop` is implemented by hand.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::cmp::Ordering;
use std::fmt;

/// An owned link to a subtree; `None` is an empty subtree.
type Link<T> = Option<Box<Node<T>>>;

struct Node<T> {
    value: T,
    left: Link<T>,
    right: Link<T>,
}

impl<T> Node<T> {
    fn leaf(value: T) -> Box<Self> {
        Box::new(Self {
            value,
            left: None,
            right: None,
        })
    }
}

/// An unbalanced binary search tree of distinct values.
///
/// Invariant: for every node, all values in `left` are `<` its value and all
/// values in `right` are `>` it. `len` equals the number of nodes.
///
/// ```
/// use dsa::datastructures::binarysearchtree::BinarySearchTree;
///
/// let mut tree = BinarySearchTree::new();
/// for x in [50, 30, 70, 20, 40] {
///     tree.insert(x);
/// }
/// assert!(!tree.insert(40), "duplicates are rejected");
/// assert_eq!(tree.inorder(), vec![20, 30, 40, 50, 70]);
/// assert!(tree.remove(&50)); // two children: replaced by successor 70
/// assert_eq!(tree.preorder(), vec![70, 30, 20, 40]);
/// assert_eq!(tree.min(), Ok(&20));
/// ```
pub struct BinarySearchTree<T> {
    root: Link<T>,
    len: usize,
}

impl<T> Default for BinarySearchTree<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> BinarySearchTree<T> {
    /// Creates an empty tree. O(1).
    pub fn new() -> Self {
        Self { root: None, len: 0 }
    }

    /// Number of values stored. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the tree has no nodes. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of nodes on the longest root-to-leaf path; an empty tree has
    /// height 0 and a single node has height 1. O(n).
    pub fn height(&self) -> usize {
        let mut tallest = 0;
        let mut stack: Vec<(&Node<T>, usize)> = Vec::new();
        if let Some(root) = self.root.as_deref() {
            stack.push((root, 1));
        }
        while let Some((node, depth)) = stack.pop() {
            tallest = tallest.max(depth);
            for child in [node.left.as_deref(), node.right.as_deref()]
                .into_iter()
                .flatten()
            {
                stack.push((child, depth + 1));
            }
        }
        tallest
    }

    /// Smallest value: keep going left. O(height).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the tree is empty.
    pub fn min(&self) -> Result<&T, DsaError> {
        let mut node = self.root.as_deref().ok_or(DsaError::Empty)?;
        while let Some(left) = node.left.as_deref() {
            node = left;
        }
        Ok(&node.value)
    }

    /// Largest value: keep going right. O(height).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the tree is empty.
    pub fn max(&self) -> Result<&T, DsaError> {
        let mut node = self.root.as_deref().ok_or(DsaError::Empty)?;
        while let Some(right) = node.right.as_deref() {
            node = right;
        }
        Ok(&node.value)
    }
}

impl<T: Ord> BinarySearchTree<T> {
    /// Adds `value`. Returns `false` (and changes nothing) if it is already
    /// present. O(height).
    pub fn insert(&mut self, value: T) -> bool {
        let mut link = &mut self.root;
        // Decide the direction with a shared borrow first; then take the
        // mutable step. This keeps the borrow checker happy without unsafe.
        loop {
            let go_left = match link.as_deref() {
                None => break,
                Some(node) => match value.cmp(&node.value) {
                    Ordering::Equal => return false,
                    Ordering::Less => true,
                    Ordering::Greater => false,
                },
            };
            match link {
                Some(node) => {
                    link = if go_left {
                        &mut node.left
                    } else {
                        &mut node.right
                    }
                }
                None => break,
            }
        }
        *link = Some(Node::leaf(value));
        self.len += 1;
        true
    }

    /// `true` if `value` is in the tree. O(height).
    pub fn contains(&self, value: &T) -> bool {
        let mut cursor = self.root.as_deref();
        while let Some(node) = cursor {
            cursor = match value.cmp(&node.value) {
                Ordering::Equal => return true,
                Ordering::Less => node.left.as_deref(),
                Ordering::Greater => node.right.as_deref(),
            };
        }
        false
    }

    /// Removes `value` if present and returns whether it was. O(height).
    ///
    /// The three textbook cases:
    /// 1. **Leaf**: just unlink it.
    /// 2. **One child**: the child takes the node's place.
    /// 3. **Two children**: copy in the *in-order successor* (the smallest
    ///    value of the right subtree), then unlink the successor's old node,
    ///    which has no left child so it is case 1 or 2.
    pub fn remove(&mut self, value: &T) -> bool {
        // Find the link that owns the node to delete.
        let mut link = &mut self.root;
        loop {
            let go_left = match link.as_deref() {
                None => return false,
                Some(node) => match value.cmp(&node.value) {
                    Ordering::Equal => break,
                    Ordering::Less => true,
                    Ordering::Greater => false,
                },
            };
            match link {
                Some(node) => {
                    link = if go_left {
                        &mut node.left
                    } else {
                        &mut node.right
                    }
                }
                None => return false,
            }
        }
        let Some(mut node) = link.take() else {
            return false;
        };
        *link = match (node.left.take(), node.right.take()) {
            (None, None) => None,
            (Some(only), None) | (None, Some(only)) => Some(only),
            (Some(left), Some(right)) => {
                node.left = Some(left);
                node.right = Some(right);
                if let Some(successor) = Self::take_min(&mut node.right) {
                    node.value = successor;
                }
                Some(node)
            }
        };
        self.len -= 1;
        true
    }

    /// Unlinks the leftmost node of the subtree at `link` and returns its
    /// value. Its right child (it has no left one) takes its place.
    fn take_min(mut link: &mut Link<T>) -> Option<T> {
        while link.as_ref()?.left.is_some() {
            link = &mut link.as_mut()?.left;
        }
        let node = link.take()?;
        *link = node.right;
        Some(node.value)
    }
}

impl<T: Clone> BinarySearchTree<T> {
    /// Values in sorted order (left, node, right). O(n).
    pub fn inorder(&self) -> Vec<T> {
        let mut out = Vec::with_capacity(self.len);
        let mut stack: Vec<&Node<T>> = Vec::new();
        let mut cursor = self.root.as_deref();
        loop {
            // Dive left, remembering the path; then visit and turn right.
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

    /// Values in pre-order (node, left, right). Re-inserting them in this
    /// order rebuilds the same shape, which is why the fixtures use it. O(n).
    pub fn preorder(&self) -> Vec<T> {
        let mut out = Vec::with_capacity(self.len);
        let mut stack: Vec<&Node<T>> = self.root.as_deref().into_iter().collect();
        while let Some(node) = stack.pop() {
            out.push(node.value.clone());
            // Push right first so that left is popped (visited) first.
            stack.extend(node.right.as_deref());
            stack.extend(node.left.as_deref());
        }
        out
    }
}

impl<T> Drop for BinarySearchTree<T> {
    /// Frees nodes with an explicit stack. The derived drop would recurse
    /// once per level and can overflow on a degenerate (list-shaped) tree.
    fn drop(&mut self) {
        let mut stack: Vec<Box<Node<T>>> = self.root.take().into_iter().collect();
        while let Some(mut node) = stack.pop() {
            stack.extend(node.left.take());
            stack.extend(node.right.take());
        }
    }
}

impl<T: fmt::Debug + Clone> fmt::Debug for BinarySearchTree<T> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("BinarySearchTree")
            .field("len", &self.len)
            .field("preorder", &self.preorder())
            .finish()
    }
}

impl<T: Ord> FromIterator<T> for BinarySearchTree<T> {
    /// Inserts every item in iteration order (duplicates are skipped).
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut tree = Self::new();
        for item in iter {
            tree.insert(item);
        }
        tree
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> BinarySearchTree<i32> {
        [50, 30, 70, 20, 40, 60, 80, 65].into_iter().collect()
    }

    #[test]
    fn empty_tree() {
        let mut t: BinarySearchTree<i32> = BinarySearchTree::new();
        assert_eq!(t.len(), 0);
        assert_eq!(t.height(), 0);
        assert_eq!(t.min(), Err(DsaError::Empty));
        assert_eq!(t.max(), Err(DsaError::Empty));
        assert!(t.inorder().is_empty());
        assert!(!t.contains(&1));
        assert!(!t.remove(&1));
    }

    #[test]
    fn insert_rejects_duplicates() {
        let mut t = sample();
        assert!(!t.insert(40));
        assert_eq!(t.len(), 8);
        assert!(t.insert(45));
        assert_eq!(t.len(), 9);
    }

    #[test]
    fn traversals_and_extremes() {
        let t = sample();
        assert_eq!(t.inorder(), vec![20, 30, 40, 50, 60, 65, 70, 80]);
        assert_eq!(t.preorder(), vec![50, 30, 20, 40, 70, 60, 65, 80]);
        assert_eq!(t.height(), 4);
        assert_eq!(t.min(), Ok(&20));
        assert_eq!(t.max(), Ok(&80));
        assert!(t.contains(&65));
        assert!(!t.contains(&66));
    }

    #[test]
    fn remove_leaf() {
        let mut t = sample();
        assert!(t.remove(&20));
        assert_eq!(t.preorder(), vec![50, 30, 40, 70, 60, 65, 80]);
    }

    #[test]
    fn remove_node_with_one_child() {
        let mut t = sample();
        assert!(t.remove(&60));
        assert_eq!(t.preorder(), vec![50, 30, 20, 40, 70, 65, 80]);
    }

    #[test]
    fn remove_root_with_two_children_uses_successor() {
        let mut t = sample();
        assert!(t.remove(&50));
        // 60 is the smallest value right of 50; its child 65 moves up.
        assert_eq!(t.preorder(), vec![60, 30, 20, 40, 70, 65, 80]);
        assert!(!t.remove(&50));
        assert_eq!(t.len(), 7);
    }

    #[test]
    fn sorted_inserts_degenerate_into_a_list() {
        let t: BinarySearchTree<i32> = (1..=6).collect();
        assert_eq!(t.height(), 6);
        assert_eq!(t.preorder(), vec![1, 2, 3, 4, 5, 6]);
    }

    #[test]
    fn deep_tree_does_not_overflow_the_stack() {
        // Tens of thousands of levels would blow a recursive traversal or a recursive Drop.
        let mut t: BinarySearchTree<u32> = (0..10_000).collect();
        assert_eq!(t.height(), 10_000);
        assert_eq!(t.inorder().len(), 10_000);
        assert!(t.remove(&9_999));
        assert_eq!(t.max(), Ok(&9_998));
    }

    #[test]
    fn removing_everything_empties_the_tree() {
        let mut t = sample();
        for x in [50, 30, 70, 20, 40, 60, 80, 65] {
            assert!(t.remove(&x));
        }
        assert!(t.is_empty());
        assert_eq!(t.height(), 0);
    }
}
