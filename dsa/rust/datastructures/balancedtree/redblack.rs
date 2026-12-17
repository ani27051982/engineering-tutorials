//! # Red-black tree (CLRS)
//!
//! A binary search tree whose nodes are coloured red or black under five
//! rules (CLRS, chapter 13):
//!
//! 1. Every node is red or black.
//! 2. The root is black.
//! 3. Every leaf (the `nil` sentinel) is black.
//! 4. A red node has two black children (no red-red edge).
//! 5. Every path from a node down to a leaf has the same number of black
//!    nodes (its **black height**).
//!
//! Rules 4 and 5 together mean the longest path (alternating red and black)
//! is at most twice the shortest (all black), so `h ≤ 2·log2(n + 1)`.
//!
//! **Insert** adds a red node like a BST insert (a red node cannot break
//! rule 5), then `insert_fixup` repairs a red-red edge with the uncle `y`:
//! * case 1, uncle red: recolour parent and uncle black, grandparent red,
//!   and continue from the grandparent;
//! * case 2, uncle black and `z` an "inner" child: rotate at the parent to
//!   turn it into case 3;
//! * case 3, uncle black and `z` an "outer" child: recolour parent black,
//!   grandparent red, rotate at the grandparent. Done.
//!
//! Finally the root is coloured black (case 1 may have made it red).
//!
//! **Delete** follows `RB-DELETE`: a node with two children is replaced by
//! its in-order successor, which takes over the deleted node's colour. If
//! the colour actually removed from the tree was black, one path is now a
//! black short, and `delete_fixup` repairs it from the node `x` that moved
//! into the hole, using the sibling `w`: case 1 sibling red; case 2 sibling
//! black with two black children; case 3 sibling black, near nephew red,
//! far nephew black; case 4 far nephew red. Each has a mirror image.
//!
//! | Operation | Time |
//! |---|---|
//! | `insert`, `remove`, `contains`, `min`, `max` | O(log n) worst case, at most 2 (insert) or 3 (delete) rotations |
//! | `len` | O(1) |
//! | `height`, `black_height` | O(n), O(log n) |
//! | `inorder`, `preorder_colors`, `validate` | O(n) |
//!
//! ## Why an arena with a sentinel
//!
//! CLRS relies on **parent links** and on one shared black `nil` node that
//! stands for every empty child and for the root's parent. The delete fix-up
//! even reads `x.parent` when `x` is `nil`. Parent links mean two owners per
//! node, which `Box` cannot express, so the nodes live in a `Vec` (an arena,
//! as in the linked-list lessons) and a link is an index. Slot 0 is the
//! sentinel. With that, the book's pseudocode translates line by line.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::cmp::Ordering;

/// The colour of a node.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Color {
    /// Red: may not have a red child.
    Red,
    /// Black: counts toward the black height.
    Black,
}

impl Color {
    /// `"R"` or `"B"`, as the shared fixtures write colours.
    pub fn letter(self) -> &'static str {
        match self {
            Color::Red => "R",
            Color::Black => "B",
        }
    }
}

/// Index of the shared black sentinel.
const NIL: usize = 0;

#[derive(Debug, Clone)]
struct Node<T> {
    /// `None` only for the sentinel and for freed slots.
    value: Option<T>,
    color: Color,
    left: usize,
    right: usize,
    parent: usize,
}

/// A red-black tree of distinct values, following CLRS `RB-INSERT` and
/// `RB-DELETE`.
///
/// Invariants (true after every public method returns): the five
/// red-black rules, strict BST order, consistent parent links, and `len`
/// equal to the node count. [`RedBlackTree::validate`] checks them all.
///
/// ```
/// use dsa::datastructures::balancedtree::redblack::{Color, RedBlackTree};
///
/// let mut tree: RedBlackTree<i32> = (1..=5).collect();
/// assert_eq!(
///     tree.preorder_colors(),
///     vec![(2, Color::Black), (1, Color::Black), (4, Color::Black), (3, Color::Red), (5, Color::Red)]
/// );
/// assert_eq!(tree.black_height(), 2);
/// assert!(tree.remove(&2));
/// assert!(tree.validate());
/// assert_eq!(tree.inorder(), vec![1, 3, 4, 5]);
/// ```
#[derive(Debug, Clone)]
pub struct RedBlackTree<T> {
    nodes: Vec<Node<T>>,
    free: Vec<usize>,
    root: usize,
    len: usize,
}

impl<T> Default for RedBlackTree<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> RedBlackTree<T> {
    /// Creates an empty tree (just the sentinel). O(1).
    pub fn new() -> Self {
        let sentinel = Node {
            value: None,
            color: Color::Black,
            left: NIL,
            right: NIL,
            parent: NIL,
        };
        Self {
            nodes: vec![sentinel],
            free: Vec::new(),
            root: NIL,
            len: 0,
        }
    }

    /// Number of values. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the tree is empty. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Nodes on the longest root-to-leaf path, the sentinel not counted;
    /// empty 0. O(n).
    pub fn height(&self) -> usize {
        fn height<T>(tree: &RedBlackTree<T>, n: usize) -> usize {
            if n == NIL {
                return 0;
            }
            let node = &tree.nodes[n];
            1 + height(tree, node.left).max(height(tree, node.right))
        }
        height(self, self.root)
    }

    /// Black nodes on the path from the root down to a leaf, root included,
    /// sentinel excluded: empty 0, a single node 1. By rule 5 any path gives
    /// the same count, so this follows the left spine. O(log n).
    pub fn black_height(&self) -> usize {
        let mut count = 0;
        let mut n = self.root;
        while n != NIL {
            count += usize::from(self.nodes[n].color == Color::Black);
            n = self.nodes[n].left;
        }
        count
    }

    /// Smallest value. O(log n).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the tree is empty.
    pub fn min(&self) -> Result<&T, DsaError> {
        if self.root == NIL {
            return Err(DsaError::Empty);
        }
        Ok(self.value(self.minimum(self.root)))
    }

    /// Largest value. O(log n).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the tree is empty.
    pub fn max(&self) -> Result<&T, DsaError> {
        let mut n = self.root;
        if n == NIL {
            return Err(DsaError::Empty);
        }
        while self.nodes[n].right != NIL {
            n = self.nodes[n].right;
        }
        Ok(self.value(n))
    }

    /// Leftmost node of the subtree rooted at `n` (CLRS `TREE-MINIMUM`).
    fn minimum(&self, mut n: usize) -> usize {
        while self.nodes[n].left != NIL {
            n = self.nodes[n].left;
        }
        n
    }

    /// The value of a real (non-sentinel) node.
    ///
    /// # Panics
    /// Only if called on the sentinel or a freed slot, which would be a bug
    /// in this module, never a caller error.
    fn value(&self, n: usize) -> &T {
        self.nodes[n]
            .value
            .as_ref()
            .expect("invariant: only the sentinel and freed slots have no value")
    }

    fn color(&self, n: usize) -> Color {
        self.nodes[n].color
    }

    fn set_color(&mut self, n: usize, color: Color) {
        self.nodes[n].color = color;
    }

    fn parent(&self, n: usize) -> usize {
        self.nodes[n].parent
    }

    /// CLRS `LEFT-ROTATE(x)`: `x`'s right child `y` comes up.
    fn left_rotate(&mut self, x: usize) {
        let y = self.nodes[x].right;
        let y_left = self.nodes[y].left;
        self.nodes[x].right = y_left;
        if y_left != NIL {
            self.nodes[y_left].parent = x;
        }
        let xp = self.parent(x);
        self.nodes[y].parent = xp;
        if xp == NIL {
            self.root = y;
        } else if x == self.nodes[xp].left {
            self.nodes[xp].left = y;
        } else {
            self.nodes[xp].right = y;
        }
        self.nodes[y].left = x;
        self.nodes[x].parent = y;
    }

    /// CLRS `RIGHT-ROTATE(x)`: mirror image of [`Self::left_rotate`].
    fn right_rotate(&mut self, x: usize) {
        let y = self.nodes[x].left;
        let y_right = self.nodes[y].right;
        self.nodes[x].left = y_right;
        if y_right != NIL {
            self.nodes[y_right].parent = x;
        }
        let xp = self.parent(x);
        self.nodes[y].parent = xp;
        if xp == NIL {
            self.root = y;
        } else if x == self.nodes[xp].right {
            self.nodes[xp].right = y;
        } else {
            self.nodes[xp].left = y;
        }
        self.nodes[y].right = x;
        self.nodes[x].parent = y;
    }

    /// CLRS `RB-INSERT-FIXUP(z)`: removes the red-red edge above `z`.
    fn insert_fixup(&mut self, mut z: usize) {
        while self.color(self.parent(z)) == Color::Red {
            let p = self.parent(z);
            let g = self.parent(p);
            if p == self.nodes[g].left {
                let uncle = self.nodes[g].right;
                if self.color(uncle) == Color::Red {
                    // Case 1: recolour and move the problem two levels up.
                    self.set_color(p, Color::Black);
                    self.set_color(uncle, Color::Black);
                    self.set_color(g, Color::Red);
                    z = g;
                } else {
                    if z == self.nodes[p].right {
                        // Case 2: inner child; rotate it into the outer position.
                        z = p;
                        self.left_rotate(z);
                    }
                    // Case 3: outer child.
                    let p = self.parent(z);
                    let g = self.parent(p);
                    self.set_color(p, Color::Black);
                    self.set_color(g, Color::Red);
                    self.right_rotate(g);
                }
            } else {
                let uncle = self.nodes[g].left;
                if self.color(uncle) == Color::Red {
                    self.set_color(p, Color::Black);
                    self.set_color(uncle, Color::Black);
                    self.set_color(g, Color::Red);
                    z = g;
                } else {
                    if z == self.nodes[p].left {
                        z = p;
                        self.right_rotate(z);
                    }
                    let p = self.parent(z);
                    let g = self.parent(p);
                    self.set_color(p, Color::Black);
                    self.set_color(g, Color::Red);
                    self.left_rotate(g);
                }
            }
        }
        // Case 1 can colour the root red; rule 2 says it is black.
        let root = self.root;
        self.set_color(root, Color::Black);
    }

    /// CLRS `RB-TRANSPLANT(u, v)`: `v` takes `u`'s place under `u`'s parent.
    /// `v.parent` is set even when `v` is the sentinel: the delete fix-up
    /// reads it.
    fn transplant(&mut self, u: usize, v: usize) {
        let up = self.parent(u);
        if up == NIL {
            self.root = v;
        } else if u == self.nodes[up].left {
            self.nodes[up].left = v;
        } else {
            self.nodes[up].right = v;
        }
        self.nodes[v].parent = up;
    }

    /// CLRS `RB-DELETE-FIXUP(x)`: `x` carries an "extra black"; push it up
    /// or resolve it with the sibling `w`.
    fn delete_fixup(&mut self, mut x: usize) {
        while x != self.root && self.color(x) == Color::Black {
            let p = self.parent(x);
            if x == self.nodes[p].left {
                let mut w = self.nodes[p].right;
                if self.color(w) == Color::Red {
                    // Case 1: make the sibling black.
                    self.set_color(w, Color::Black);
                    self.set_color(p, Color::Red);
                    self.left_rotate(p);
                    w = self.nodes[self.parent(x)].right;
                }
                let (near, far) = (self.nodes[w].left, self.nodes[w].right);
                if self.color(near) == Color::Black && self.color(far) == Color::Black {
                    // Case 2: take one black off both sides, move up.
                    self.set_color(w, Color::Red);
                    x = self.parent(x);
                } else {
                    if self.color(far) == Color::Black {
                        // Case 3: turn into case 4.
                        self.set_color(near, Color::Black);
                        self.set_color(w, Color::Red);
                        self.right_rotate(w);
                        w = self.nodes[self.parent(x)].right;
                    }
                    // Case 4: one rotation absorbs the extra black.
                    let p = self.parent(x);
                    self.set_color(w, self.color(p));
                    self.set_color(p, Color::Black);
                    let far = self.nodes[w].right;
                    self.set_color(far, Color::Black);
                    self.left_rotate(p);
                    x = self.root;
                }
            } else {
                let mut w = self.nodes[p].left;
                if self.color(w) == Color::Red {
                    self.set_color(w, Color::Black);
                    self.set_color(p, Color::Red);
                    self.right_rotate(p);
                    w = self.nodes[self.parent(x)].left;
                }
                let (near, far) = (self.nodes[w].right, self.nodes[w].left);
                if self.color(near) == Color::Black && self.color(far) == Color::Black {
                    self.set_color(w, Color::Red);
                    x = self.parent(x);
                } else {
                    if self.color(far) == Color::Black {
                        self.set_color(near, Color::Black);
                        self.set_color(w, Color::Red);
                        self.left_rotate(w);
                        w = self.nodes[self.parent(x)].left;
                    }
                    let p = self.parent(x);
                    self.set_color(w, self.color(p));
                    self.set_color(p, Color::Black);
                    let far = self.nodes[w].left;
                    self.set_color(far, Color::Black);
                    self.right_rotate(p);
                    x = self.root;
                }
            }
        }
        self.set_color(x, Color::Black);
    }

    fn allocate(&mut self, value: T, parent: usize) -> usize {
        let node = Node {
            value: Some(value),
            color: Color::Red,
            left: NIL,
            right: NIL,
            parent,
        };
        match self.free.pop() {
            Some(index) => {
                self.nodes[index] = node;
                index
            }
            None => {
                self.nodes.push(node);
                self.nodes.len() - 1
            }
        }
    }
}

impl<T: Ord> RedBlackTree<T> {
    /// The node holding `value`, or `None`. O(log n).
    fn find(&self, value: &T) -> Option<usize> {
        let mut n = self.root;
        while n != NIL {
            n = match value.cmp(self.value(n)) {
                Ordering::Equal => return Some(n),
                Ordering::Less => self.nodes[n].left,
                Ordering::Greater => self.nodes[n].right,
            };
        }
        None
    }

    /// `true` if `value` is stored. O(log n).
    pub fn contains(&self, value: &T) -> bool {
        self.find(value).is_some()
    }

    /// Adds `value` (CLRS `RB-INSERT`); returns `false` for a duplicate.
    /// O(log n).
    pub fn insert(&mut self, value: T) -> bool {
        let mut parent = NIL;
        let mut n = self.root;
        let mut go_left = false;
        while n != NIL {
            parent = n;
            match value.cmp(self.value(n)) {
                Ordering::Equal => return false,
                Ordering::Less => {
                    go_left = true;
                    n = self.nodes[n].left;
                }
                Ordering::Greater => {
                    go_left = false;
                    n = self.nodes[n].right;
                }
            }
        }
        let z = self.allocate(value, parent);
        if parent == NIL {
            self.root = z;
        } else if go_left {
            self.nodes[parent].left = z;
        } else {
            self.nodes[parent].right = z;
        }
        self.insert_fixup(z);
        self.len += 1;
        true
    }

    /// Removes `value` (CLRS `RB-DELETE`); returns whether it was present.
    /// O(log n).
    pub fn remove(&mut self, value: &T) -> bool {
        let Some(z) = self.find(value) else {
            return false;
        };
        let mut removed_color = self.color(z);
        let x;
        let (z_left, z_right) = (self.nodes[z].left, self.nodes[z].right);
        if z_left == NIL {
            x = z_right;
            self.transplant(z, z_right);
        } else if z_right == NIL {
            x = z_left;
            self.transplant(z, z_left);
        } else {
            // Two children: the successor y moves into z's place and takes
            // z's colour, so the colour that really leaves is y's.
            let y = self.minimum(z_right);
            removed_color = self.color(y);
            x = self.nodes[y].right;
            if self.parent(y) == z {
                self.nodes[x].parent = y; // matters when x is the sentinel
            } else {
                self.transplant(y, x);
                self.nodes[y].right = z_right;
                self.nodes[z_right].parent = y;
            }
            self.transplant(z, y);
            self.nodes[y].left = z_left;
            self.nodes[z_left].parent = y;
            self.set_color(y, self.color(z));
        }
        if removed_color == Color::Black {
            self.delete_fixup(x);
        }
        // Free z's slot; the sentinel's parent link is scratch space.
        self.nodes[z].value = None;
        self.free.push(z);
        self.nodes[NIL].parent = NIL;
        self.len -= 1;
        true
    }

    /// Checks every invariant: black root, no red node with a red child,
    /// equal black height on every path, strict BST order, consistent parent
    /// links and `len` equal to the node count. Always `true` for a correct
    /// implementation. O(n).
    pub fn validate(&self) -> bool {
        /// Returns (black height, size) if the subtree is valid within (lo, hi).
        fn check<T: Ord>(
            tree: &RedBlackTree<T>,
            n: usize,
            lo: Option<&T>,
            hi: Option<&T>,
        ) -> Option<(usize, usize)> {
            if n == NIL {
                return Some((0, 0));
            }
            let node = &tree.nodes[n];
            let value = node.value.as_ref()?;
            if lo.is_some_and(|lo| value <= lo) || hi.is_some_and(|hi| value >= hi) {
                return None;
            }
            for child in [node.left, node.right] {
                if child != NIL && tree.nodes[child].parent != n {
                    return None;
                }
                if node.color == Color::Red && tree.nodes[child].color == Color::Red {
                    return None;
                }
            }
            let (bl, sl) = check(tree, node.left, lo, Some(value))?;
            let (br, sr) = check(tree, node.right, Some(value), hi)?;
            let own = usize::from(node.color == Color::Black);
            (bl == br).then_some((bl + own, 1 + sl + sr))
        }
        self.color(self.root) == Color::Black
            && self.color(NIL) == Color::Black
            && check(self, self.root, None, None).is_some_and(|(_, size)| size == self.len)
    }
}

impl<T: Clone> RedBlackTree<T> {
    /// Values in ascending order. O(n).
    pub fn inorder(&self) -> Vec<T> {
        fn walk<T: Clone>(tree: &RedBlackTree<T>, n: usize, out: &mut Vec<T>) {
            if n != NIL {
                walk(tree, tree.nodes[n].left, out);
                out.push(tree.value(n).clone());
                walk(tree, tree.nodes[n].right, out);
            }
        }
        let mut out = Vec::with_capacity(self.len);
        walk(self, self.root, &mut out);
        out
    }

    /// Preorder `(value, colour)` pairs: pins down both shape and colours.
    /// O(n). (The fixtures write each pair as `[value, "R" | "B"]`.)
    pub fn preorder_colors(&self) -> Vec<(T, Color)> {
        fn walk<T: Clone>(tree: &RedBlackTree<T>, n: usize, out: &mut Vec<(T, Color)>) {
            if n != NIL {
                out.push((tree.value(n).clone(), tree.color(n)));
                walk(tree, tree.nodes[n].left, out);
                walk(tree, tree.nodes[n].right, out);
            }
        }
        let mut out = Vec::with_capacity(self.len);
        walk(self, self.root, &mut out);
        out
    }
}

impl<T: Ord> FromIterator<T> for RedBlackTree<T> {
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
    use Color::{Black as B, Red as R};

    #[test]
    fn empty_tree() {
        let mut tree: RedBlackTree<i32> = RedBlackTree::new();
        assert_eq!(tree.min(), Err(DsaError::Empty));
        assert_eq!(tree.max(), Err(DsaError::Empty));
        assert!(!tree.remove(&3));
        assert_eq!((tree.height(), tree.black_height()), (0, 0));
        assert!(tree.validate());
    }

    #[test]
    fn root_is_recoloured_black() {
        let mut tree = RedBlackTree::new();
        tree.insert(10);
        assert_eq!(tree.preorder_colors(), vec![(10, B)]);
        tree.insert(5);
        tree.insert(15);
        tree.insert(1); // case 1 recolours up to the root, which goes red...
        assert_eq!(
            tree.preorder_colors(),
            vec![(10, B), (5, B), (1, R), (15, B)]
        );
        assert!(tree.validate()); // ...and is coloured black again
    }

    #[test]
    fn insert_cases_two_and_three() {
        // 1, 3, 2: z = 2 is an inner child -> case 2 then case 3.
        let tree: RedBlackTree<i32> = [1, 3, 2].into_iter().collect();
        assert_eq!(tree.preorder_colors(), vec![(2, B), (1, R), (3, R)]);
        let tree: RedBlackTree<i32> = [3, 1, 2].into_iter().collect();
        assert_eq!(tree.preorder_colors(), vec![(2, B), (1, R), (3, R)]);
    }

    #[test]
    fn delete_black_leaf_uses_parent_of_nil() {
        // Removing the black leaf 1 leaves x = nil; the fix-up must reach
        // the sibling through nil's parent link set by transplant.
        let mut tree: RedBlackTree<i32> = (1..=6).collect();
        assert!(tree.remove(&1));
        assert!(tree.validate());
        assert_eq!(tree.inorder(), vec![2, 3, 4, 5, 6]);
    }

    #[test]
    fn duplicates_rejected_and_slots_reused() {
        let mut tree: RedBlackTree<i32> = (0..10).collect();
        assert!(!tree.insert(5));
        for x in 0..10 {
            assert!(tree.remove(&x));
            assert!(tree.insert(x + 100));
        }
        assert!(tree.validate());
        assert_eq!(tree.nodes.len(), 11, "sentinel + 10 recycled slots");
        assert_eq!((tree.min(), tree.max()), (Ok(&100), Ok(&109)));
    }

    #[test]
    fn stays_within_the_height_bound() {
        let mut tree = RedBlackTree::new();
        // A scrambled but deterministic order, then removals of every third.
        let values: Vec<u32> = (0..2000).map(|i| (i * 7919) % 2000).collect();
        for &v in &values {
            tree.insert(v);
            assert!(tree.height() as f64 <= 2.0 * ((tree.len() + 1) as f64).log2());
        }
        assert!(tree.validate());
        for &v in values.iter().step_by(3) {
            assert!(tree.remove(&v));
        }
        assert!(tree.validate());
        assert!(tree.height() as f64 <= 2.0 * ((tree.len() + 1) as f64).log2());
        assert_eq!(tree.inorder().len(), tree.len());
    }

    #[test]
    fn color_letters() {
        assert_eq!(R.letter(), "R");
        assert_eq!(B.letter(), "B");
    }
}
