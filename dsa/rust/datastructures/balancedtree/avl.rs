//! # AVL tree
//!
//! A binary search tree where every node stores its height (a leaf has
//! height 1) and keeps its **balance** `height(left) − height(right)` in
//! `{−1, 0, 1}`. Insert and remove work like the plain BST, recursively;
//! then, on the way back up, every node on the path recomputes its height
//! and, if its balance reached ±2, is fixed with one or two rotations:
//!
//! | balance | child's balance | fix | name |
//! |---|---|---|---|
//! | `> 1` | left child `≥ 0` | rotate right | LL |
//! | `> 1` | left child `< 0` | rotate left at the left child, then right | LR |
//! | `< −1` | right child `≤ 0` | rotate left | RR |
//! | `< −1` | right child `> 0` | rotate right at the right child, then left | RL |
//!
//! A child with balance exactly 0 only happens on removal, and then a
//! **single** rotation is correct (a double rotation would leave the tree
//! unbalanced the other way).
//!
//! After a rotation the two nodes that moved must recompute their heights
//! **bottom-up**: first the node that went down, then the one that came up,
//! because the upper height is computed from the lower one.
//!
//! | Operation | Time |
//! |---|---|
//! | `insert`, `remove`, `contains`, `min`, `max` | O(log n) worst case |
//! | `height`, `len` | O(1) |
//! | `inorder`, `preorder`, `validate` | O(n) |
//!
//! Height bound: `h < 1.4405·log2(n + 2) − 0.3277`, so the recursion depth
//! is tiny (under 45 levels for a billion values).
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::cmp::Ordering;

type Link<T> = Option<Box<Node<T>>>;

#[derive(Debug, Clone)]
struct Node<T> {
    value: T,
    /// Nodes on the longest path down from here; a leaf has height 1.
    height: usize,
    left: Link<T>,
    right: Link<T>,
}

fn height<T>(link: &Link<T>) -> usize {
    link.as_ref().map_or(0, |n| n.height)
}

/// `height(left) − height(right)`; positive means left-heavy.
fn balance<T>(link: &Link<T>) -> isize {
    link.as_ref()
        .map_or(0, |n| height(&n.left) as isize - height(&n.right) as isize)
}

impl<T> Node<T> {
    fn update_height(&mut self) {
        self.height = 1 + height(&self.left).max(height(&self.right));
    }
}

/// Rotates `y` right: its left child `x` comes up, `y` goes down to the
/// right, and `x`'s right subtree moves across to become `y`'s left.
fn rotate_right<T>(mut y: Box<Node<T>>) -> Box<Node<T>> {
    let Some(mut x) = y.left.take() else {
        return y; // never called without a left child
    };
    y.left = x.right.take();
    y.update_height(); // the lower node first...
    x.right = Some(y);
    x.update_height(); // ...then the node above it
    x
}

/// Mirror image of [`rotate_right`].
fn rotate_left<T>(mut x: Box<Node<T>>) -> Box<Node<T>> {
    let Some(mut y) = x.right.take() else {
        return x;
    };
    x.right = y.left.take();
    x.update_height();
    y.left = Some(x);
    y.update_height();
    y
}

/// Recomputes `node`'s height and applies the one fix from the module table
/// if its balance is ±2. Returns the root of the (possibly rotated) subtree.
fn rebalance<T>(mut node: Box<Node<T>>) -> Box<Node<T>> {
    node.update_height();
    let b = height(&node.left) as isize - height(&node.right) as isize;
    if b > 1 {
        if balance(&node.left) < 0 {
            node.left = node.left.take().map(rotate_left); // LR
        }
        return rotate_right(node); // LL (also when the child is balanced)
    }
    if b < -1 {
        if balance(&node.right) > 0 {
            node.right = node.right.take().map(rotate_right); // RL
        }
        return rotate_left(node); // RR
    }
    node
}

/// An AVL tree of distinct values.
///
/// Invariants (true after every public method returns): strict BST order;
/// every stored `height` is correct; every balance is in `{−1, 0, 1}`; `len`
/// is the number of nodes. [`AvlTree::validate`] checks all of them.
///
/// ```
/// use dsa::datastructures::balancedtree::avl::AvlTree;
///
/// let mut tree: AvlTree<i32> = (1..=7).collect(); // sorted input...
/// assert_eq!(tree.height(), 3); // ...still perfectly balanced
/// assert_eq!(tree.preorder(), vec![4, 2, 1, 3, 6, 5, 7]);
/// assert!(tree.remove(&4));
/// assert!(tree.validate());
/// assert_eq!(tree.min(), Ok(&1));
/// ```
#[derive(Debug, Clone)]
pub struct AvlTree<T> {
    root: Link<T>,
    len: usize,
}

impl<T> Default for AvlTree<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> AvlTree<T> {
    /// Creates an empty tree. O(1).
    pub fn new() -> Self {
        Self { root: None, len: 0 }
    }

    /// Number of values. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the tree is empty. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Nodes on the longest root-to-leaf path (empty 0). O(1): the root
    /// stores it.
    pub fn height(&self) -> usize {
        height(&self.root)
    }

    /// Smallest value. O(log n).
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

    /// Largest value. O(log n).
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

impl<T: Ord> AvlTree<T> {
    /// Adds `value`; returns `false` (and changes nothing) for a duplicate.
    /// O(log n), at most one single or double rotation.
    pub fn insert(&mut self, value: T) -> bool {
        fn insert<T: Ord>(link: Link<T>, value: T, added: &mut bool) -> Box<Node<T>> {
            let Some(mut node) = link else {
                *added = true;
                return Box::new(Node {
                    value,
                    height: 1,
                    left: None,
                    right: None,
                });
            };
            match value.cmp(&node.value) {
                Ordering::Equal => return node,
                Ordering::Less => node.left = Some(insert(node.left.take(), value, added)),
                Ordering::Greater => node.right = Some(insert(node.right.take(), value, added)),
            }
            rebalance(node)
        }
        let mut added = false;
        self.root = Some(insert(self.root.take(), value, &mut added));
        self.len += usize::from(added);
        added
    }

    /// Removes `value`; returns whether it was present. O(log n).
    ///
    /// A node with two children takes the value of its in-order successor
    /// (the minimum of its right subtree), and the successor's node is
    /// removed from the right subtree instead, as in the BST lesson. Every
    /// node on the way back up is rebalanced.
    pub fn remove(&mut self, value: &T) -> bool {
        fn remove<T: Ord>(link: Link<T>, value: &T, removed: &mut bool) -> Link<T> {
            let mut node = link?;
            match value.cmp(&node.value) {
                Ordering::Less => node.left = remove(node.left.take(), value, removed),
                Ordering::Greater => node.right = remove(node.right.take(), value, removed),
                Ordering::Equal => {
                    *removed = true;
                    match (node.left.take(), node.right.take()) {
                        (None, only) | (only, None) => return only,
                        (Some(left), Some(right)) => {
                            let (rest, successor) = remove_min(right);
                            node.value = successor;
                            node.left = Some(left);
                            node.right = rest;
                        }
                    }
                }
            }
            Some(rebalance(node))
        }
        /// Detaches the minimum of a subtree, rebalancing on the way back up.
        /// Same path and same rebalancing as removing that value by key.
        fn remove_min<T>(mut node: Box<Node<T>>) -> (Link<T>, T) {
            match node.left.take() {
                None => {
                    let Node { value, right, .. } = *node;
                    (right, value)
                }
                Some(left) => {
                    let (rest, min) = remove_min(left);
                    node.left = rest;
                    (Some(rebalance(node)), min)
                }
            }
        }
        let mut removed = false;
        self.root = remove(self.root.take(), value, &mut removed);
        self.len -= usize::from(removed);
        removed
    }

    /// `true` if `value` is stored. O(log n).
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

    /// Checks every invariant: strict BST order, correct stored heights,
    /// every balance in `{−1, 0, 1}`, and `len` equal to the node count.
    /// Always `true` for a correct implementation; tests call it after every
    /// change. O(n).
    pub fn validate(&self) -> bool {
        /// Returns (height, size) if the subtree is valid within (lo, hi).
        fn check<T: Ord>(link: &Link<T>, lo: Option<&T>, hi: Option<&T>) -> Option<(usize, usize)> {
            let Some(node) = link.as_deref() else {
                return Some((0, 0));
            };
            if lo.is_some_and(|lo| node.value <= *lo) || hi.is_some_and(|hi| node.value >= *hi) {
                return None;
            }
            let (hl, sl) = check(&node.left, lo, Some(&node.value))?;
            let (hr, sr) = check(&node.right, Some(&node.value), hi)?;
            let h = 1 + hl.max(hr);
            (hl.abs_diff(hr) <= 1 && node.height == h).then_some((h, 1 + sl + sr))
        }
        check(&self.root, None, None).is_some_and(|(_, size)| size == self.len)
    }
}

impl<T: Clone> AvlTree<T> {
    /// Values in ascending order. O(n).
    pub fn inorder(&self) -> Vec<T> {
        fn walk<T: Clone>(link: &Link<T>, out: &mut Vec<T>) {
            if let Some(n) = link {
                walk(&n.left, out);
                out.push(n.value.clone());
                walk(&n.right, out);
            }
        }
        let mut out = Vec::with_capacity(self.len);
        walk(&self.root, &mut out);
        out
    }

    /// Values in preorder (node, left, right), which pins down the shape.
    /// O(n).
    pub fn preorder(&self) -> Vec<T> {
        fn walk<T: Clone>(link: &Link<T>, out: &mut Vec<T>) {
            if let Some(n) = link {
                out.push(n.value.clone());
                walk(&n.left, out);
                walk(&n.right, out);
            }
        }
        let mut out = Vec::with_capacity(self.len);
        walk(&self.root, &mut out);
        out
    }
}

impl<T: Ord> FromIterator<T> for AvlTree<T> {
    /// Inserts every item in order; duplicates are skipped.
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

    fn avl_bound(n: usize) -> f64 {
        1.4405 * ((n + 2) as f64).log2() - 0.3277
    }

    #[test]
    fn empty_tree() {
        let mut tree: AvlTree<i32> = AvlTree::new();
        assert_eq!(tree.min(), Err(DsaError::Empty));
        assert_eq!(tree.max(), Err(DsaError::Empty));
        assert!(!tree.remove(&1));
        assert!(!tree.contains(&1));
        assert_eq!(tree.height(), 0);
        assert!(tree.validate());
    }

    #[test]
    fn the_four_insert_rotations() {
        let ll: AvlTree<i32> = [3, 2, 1].into_iter().collect();
        let rr: AvlTree<i32> = [1, 2, 3].into_iter().collect();
        let lr: AvlTree<i32> = [3, 1, 2].into_iter().collect();
        let rl: AvlTree<i32> = [1, 3, 2].into_iter().collect();
        for tree in [ll, rr, lr, rl] {
            assert_eq!(tree.preorder(), vec![2, 1, 3]);
            assert!(tree.validate());
        }
    }

    #[test]
    fn duplicates_are_rejected() {
        let mut tree: AvlTree<i32> = [5, 3].into_iter().collect();
        assert!(!tree.insert(5));
        assert_eq!(tree.len(), 2);
    }

    #[test]
    fn remove_with_balanced_child_uses_single_rotation() {
        let mut tree: AvlTree<i32> = [2, 1, 4, 3, 5].into_iter().collect();
        assert!(tree.remove(&1));
        assert_eq!(tree.preorder(), vec![4, 2, 3, 5]);
        assert!(tree.validate());
    }

    #[test]
    fn remove_two_children_uses_successor() {
        let mut tree: AvlTree<i32> = (1..=7).collect();
        assert!(tree.remove(&4));
        assert_eq!(tree.preorder(), vec![5, 2, 1, 3, 6, 7]);
        assert!(tree.validate());
    }

    #[test]
    fn stays_within_the_height_bound() {
        let mut tree = AvlTree::new();
        for n in 1..=1000 {
            tree.insert(n);
            assert!((tree.height() as f64) < avl_bound(tree.len()));
        }
        assert!(tree.validate());
        for n in (1..=1000).step_by(2) {
            assert!(tree.remove(&n));
            assert!((tree.height() as f64) < avl_bound(tree.len()));
        }
        assert!(tree.validate());
        assert_eq!(
            tree.inorder(),
            (1..=1000).filter(|n| n % 2 == 0).collect::<Vec<_>>()
        );
        assert_eq!((tree.min(), tree.max()), (Ok(&2), Ok(&1000)));
    }

    #[test]
    fn validate_detects_a_broken_height() {
        let mut tree: AvlTree<i32> = (1..=3).collect();
        if let Some(root) = tree.root.as_mut() {
            root.height = 7;
        }
        assert!(!tree.validate());
    }
}
