//go:build regression

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/array"
	"tutorials/dsa/datastructures/binarysearchtree"
	"tutorials/dsa/datastructures/linkedlist"
	"tutorials/dsa/datastructures/queue"
	"tutorials/dsa/datastructures/stack"
)

// Each dispatcher below maps the fixture's snake_case operation names to the
// Go method names (index_of -> IndexOf, to_list -> ToSlice, ...).

func TestFixtureArray(t *testing.T) {
	runScripts(t, "array", func() dispatcher {
		a := array.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push":
				a.Push(args[0])
				return nil, nil
			case "get":
				return a.Get(args[0])
			case "set":
				return nil, a.Set(args[0], args[1])
			case "insert":
				return nil, a.Insert(args[0], args[1])
			case "remove":
				return a.Remove(args[0])
			case "index_of":
				return a.IndexOf(args[0]), nil
			case "size":
				return a.Size(), nil
			case "capacity":
				return a.Capacity(), nil
			case "to_list":
				return a.ToSlice(), nil
			}
			return nil, unknown(op)
		}
	})
}

func TestFixtureLinkedList(t *testing.T) {
	runScripts(t, "linkedlist", func() dispatcher {
		l := linkedlist.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push_front":
				l.PushFront(args[0])
				return nil, nil
			case "push_back":
				l.PushBack(args[0])
				return nil, nil
			case "pop_front":
				return l.PopFront()
			case "pop_back":
				return l.PopBack()
			case "peek_front":
				return l.PeekFront()
			case "find":
				return l.Find(args[0]), nil
			case "remove":
				return l.Remove(args[0]), nil
			case "reverse":
				l.Reverse()
				return nil, nil
			case "size":
				return l.Size(), nil
			case "to_list":
				return l.ToSlice(), nil
			}
			return nil, unknown(op)
		}
	})
}

func TestFixtureStack(t *testing.T) {
	runScripts(t, "stack", func() dispatcher {
		s := stack.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push":
				s.Push(args[0])
				return nil, nil
			case "pop":
				return s.Pop()
			case "peek":
				return s.Peek()
			case "size":
				return s.Size(), nil
			case "is_empty":
				return s.IsEmpty(), nil
			}
			return nil, unknown(op)
		}
	})
}

func TestFixtureQueue(t *testing.T) {
	runScripts(t, "queue", func() dispatcher {
		q := queue.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "enqueue":
				q.Enqueue(args[0])
				return nil, nil
			case "dequeue":
				return q.Dequeue()
			case "peek":
				return q.Peek()
			case "size":
				return q.Size(), nil
			case "is_empty":
				return q.IsEmpty(), nil
			}
			return nil, unknown(op)
		}
	})
}

func TestFixtureBinarySearchTree(t *testing.T) {
	runScripts(t, "binarysearchtree", func() dispatcher {
		tree := binarysearchtree.New()
		return func(op string, args []int) (any, error) {
			switch op {
			case "insert":
				return tree.Insert(args[0]), nil
			case "contains":
				return tree.Contains(args[0]), nil
			case "remove":
				return tree.Remove(args[0]), nil
			case "min":
				return tree.Min()
			case "max":
				return tree.Max()
			case "height":
				return tree.Height(), nil
			case "size":
				return tree.Size(), nil
			case "inorder":
				return tree.InOrder(), nil
			case "preorder":
				return tree.PreOrder(), nil
			}
			return nil, unknown(op)
		}
	})
}
