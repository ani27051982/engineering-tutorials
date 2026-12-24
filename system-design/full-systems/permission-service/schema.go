// The schema: which object types exist, which relations they have, and the
// rule that computes each relation. It is written in a small language and
// checked completely when it is loaded, so a mistake stops the deploy and
// not a check at night.
//
//	type doc {
//	  parent: folder                                   stored tuples only
//	  viewer: user | group#member = (this | parent->viewer | editor) - banned
//	}
//
//	this              the tuples stored for this relation
//	editor            another relation of the same object (computed userset)
//	parent->viewer    follow parent, ask viewer there (tuple to userset)
//	|  &  -           union, intersection, exclusion
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"sort"
	"strings"
)

// Op is the kind of a rule node.
type Op string

// The rule nodes, named as in the Zanzibar paper.
const (
	OpThis      Op = "this"
	OpComputed  Op = "computed_userset"
	OpTupleTo   Op = "tuple_to_userset"
	OpUnion     Op = "union"
	OpIntersect Op = "intersection"
	OpExclude   Op = "exclusion"
)

// Rule is one node of a relation's expression.
type Rule struct {
	Op       Op
	Relation string  // computed_userset and tuple_to_userset: the relation to ask
	Tupleset string  // tuple_to_userset: the relation to follow first
	Children []*Rule // union, intersection; exclusion has two, base and removed
}

// String writes the rule in the schema language.
func (r *Rule) String() string {
	switch r.Op {
	case OpThis:
		return "this"
	case OpComputed:
		return r.Relation
	case OpTupleTo:
		return r.Tupleset + "->" + r.Relation
	}
	parts := make([]string, len(r.Children))
	for i, c := range r.Children {
		parts[i] = c.String()
		if len(c.Children) > 0 {
			parts[i] = "(" + parts[i] + ")"
		}
	}
	return strings.Join(parts, " "+opSign[r.Op]+" ")
}

var opSign = map[Op]string{OpUnion: "|", OpIntersect: "&", OpExclude: "-"}

func (r *Rule) walk(visit func(*Rule)) {
	visit(r)
	for _, c := range r.Children {
		c.walk(visit)
	}
}

// SubjectType is a kind of subject that a relation accepts in its tuples:
// "user", "folder" or "group#member".
type SubjectType struct{ Type, Relation string }

// String returns "type#relation".
func (s SubjectType) String() string { return s.Type + "#" + s.Relation }

// RelationDef is one relation of a type.
type RelationDef struct {
	Name    string
	Accepts []SubjectType
	Rule    *Rule
}

func (d *RelationDef) accepts(typ, relation string) bool {
	for _, a := range d.Accepts {
		if a.Type == typ && a.Relation == relation {
			return true
		}
	}
	return false
}

// acceptsUsersets reports whether tuples of this relation can point at
// usersets at all. If not, a check saves that read.
func (d *RelationDef) acceptsUsersets() bool {
	for _, a := range d.Accepts {
		if a.Relation != "" {
			return true
		}
	}
	return false
}

// Schema is a validated set of types. It never changes after ParseSchema.
type Schema struct {
	types    map[string]map[string]*RelationDef
	nestable map[SubjectType]bool
}

// DefaultSchema is the schema of the lesson.
const DefaultSchema = `// Users have no relations of their own.
type user

type group {
  member: user | group#member
}

type folder {
  parent: folder
  owner:  user
  editor: user | group#member = this | owner | parent->editor
  viewer: user | group#member = this | parent->viewer | editor
}

type doc {
  parent: folder
  owner:  user
  editor: user | group#member = this | owner | parent->editor
  banned: user | group#member
  viewer: user | group#member = (this | parent->viewer | editor) - banned
}
`

// MustSchema is ParseSchema for schemas that are part of the program.
func MustSchema(text string) *Schema {
	s, err := ParseSchema(text)
	if err != nil {
		panic(err)
	}
	return s
}

// Relation returns the definition of typ#relation.
func (s *Schema) Relation(typ, relation string) (*RelationDef, error) {
	rels, ok := s.types[typ]
	if !ok {
		return nil, fmt.Errorf("%w: unknown type %q", ErrBadRequest, typ)
	}
	d, ok := rels[relation]
	if !ok {
		return nil, fmt.Errorf("%w: type %s has no relation %q", ErrBadRequest, typ, relation)
	}
	return d, nil
}

// Types returns the type names in order.
func (s *Schema) Types() []string {
	out := make([]string, 0, len(s.types))
	for t := range s.types {
		out = append(out, t)
	}
	sort.Strings(out)
	return out
}

// Nestable reports whether typ#relation is pure nested membership: stored
// tuples only, pointing at users or at other relations of the same kind, and
// used as a userset somewhere. Those (here: group#member) can be answered by
// the group index or by a plain breadth-first walk.
func (s *Schema) Nestable(typ, relation string) bool { return s.nestable[SubjectType{typ, relation}] }

// CheckTuple reports whether t may be stored.
func (s *Schema) CheckTuple(t Tuple) error {
	d, err := s.Relation(t.Object.Type, t.Relation)
	if err != nil {
		return err
	}
	if !d.accepts(t.Subject.Type, t.Subject.Relation) {
		return fmt.Errorf("%w: %s does not accept %s", ErrBadRequest, SubjectType{t.Object.Type, t.Relation}, t.Subject)
	}
	return nil
}

// ParseSchema reads and validates a schema. It refuses unknown types and
// relations, computed relations that go round in circles, arrows over
// relations that are not plain links, exclusions without a base, and
// exclusions that depend on themselves.
func ParseSchema(text string) (*Schema, error) {
	p := &schemaParser{}
	p.scan(text)
	s := &Schema{types: map[string]map[string]*RelationDef{}}
	for p.err == nil && p.peek() != "" {
		p.typeDef(s)
	}
	if p.err != nil {
		return nil, p.err
	}
	if err := s.validate(); err != nil {
		return nil, err
	}
	s.findNestable()
	return s, nil
}

type word struct {
	text string
	line int
}

// schemaParser is a hand-written recursive-descent parser. The first error
// stops it: every method does nothing once err is set.
type schemaParser struct {
	words []word
	pos   int
	err   error
}

func (p *schemaParser) scan(text string) {
	for n, line := range strings.Split(text, "\n") {
		line, _, _ = strings.Cut(line, "//")
		for line = strings.TrimSpace(line); line != ""; line = strings.TrimSpace(line) {
			size := 1
			switch {
			case strings.HasPrefix(line, "->"):
				size = 2
			case isWordByte(line[0]):
				for size < len(line) && isWordByte(line[size]) {
					size++
				}
			}
			p.words = append(p.words, word{line[:size], n + 1})
			line = line[size:]
		}
	}
}

func isWordByte(c byte) bool { return c == '_' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' }

func (p *schemaParser) peek() string {
	if p.pos < len(p.words) {
		return p.words[p.pos].text
	}
	return ""
}

func (p *schemaParser) fail(format string, args ...any) {
	if p.err != nil {
		return
	}
	line := 0
	if len(p.words) > 0 {
		line = p.words[min(p.pos, len(p.words)-1)].line
	}
	p.err = fmt.Errorf("schema line %d: %s", line, fmt.Sprintf(format, args...))
}

// take consumes the next word if it is text.
func (p *schemaParser) take(text string) bool {
	if p.err != nil || p.peek() != text {
		return false
	}
	p.pos++
	return true
}

func (p *schemaParser) want(text string) {
	if !p.take(text) {
		p.fail("expected %q, found %q", text, p.peek())
	}
}

func (p *schemaParser) name(what string) string {
	w := p.peek()
	if w == "" || !isWordByte(w[0]) {
		p.fail("expected %s, found %q", what, w)
		return ""
	}
	p.pos++
	return w
}

func (p *schemaParser) typeDef(s *Schema) {
	p.want("type")
	name := p.name("a type name")
	if s.types[name] != nil {
		p.fail("type %s is defined twice", name)
	}
	rels := map[string]*RelationDef{}
	s.types[name] = rels
	if !p.take("{") {
		return
	}
	for p.err == nil && !p.take("}") {
		d := &RelationDef{Name: p.name("a relation name"), Rule: &Rule{Op: OpThis}}
		if rels[d.Name] != nil {
			p.fail("relation %s#%s is defined twice", name, d.Name)
		}
		if d.Name == "this" {
			p.fail("this is a reserved word")
		}
		rels[d.Name] = d
		typed := p.take(":")
		for more := typed; more && p.err == nil; more = p.take("|") {
			a := SubjectType{Type: p.name("a subject type")}
			if p.take("#") {
				a.Relation = p.name("a relation")
			}
			d.Accepts = append(d.Accepts, a)
		}
		if p.take("=") {
			d.Rule = p.expression()
		} else if !typed {
			p.fail("relation %s#%s needs subject types after \":\" or a rule after \"=\"", name, d.Name)
		}
	}
}

// expression reads operands joined by one kind of operator. Mixing two needs
// parentheses: a reader should never have to know which one binds tighter in
// a rule that decides who gets in.
func (p *schemaParser) expression() *Rule {
	first := p.operand()
	op := map[string]Op{"|": OpUnion, "&": OpIntersect, "-": OpExclude}[p.peek()]
	if op == "" {
		return first
	}
	r := &Rule{Op: op, Children: []*Rule{first}}
	for p.take(opSign[op]) {
		r.Children = append(r.Children, p.operand())
	}
	switch next := p.peek(); {
	case next == "|" || next == "&" || next == "-":
		p.fail("put parentheses around parts with different operators")
	case op == OpExclude && len(r.Children) > 2:
		p.fail("an exclusion has one base and one removed part")
	}
	return r
}

func (p *schemaParser) operand() *Rule {
	if p.peek() == "-" {
		p.fail("an exclusion needs a base before the -")
	}
	if p.take("(") {
		r := p.expression()
		p.want(")")
		return r
	}
	name := p.name("this, a relation or a parenthesis")
	if name == "this" {
		return &Rule{Op: OpThis}
	}
	if p.take("->") {
		return &Rule{Op: OpTupleTo, Tupleset: name, Relation: p.name("a relation after ->")}
	}
	return &Rule{Op: OpComputed, Relation: name}
}

// dependency is an edge of the graph "to know this relation I may have to
// know that one". Negative edges come from the removed side of an exclusion.
type dependency struct {
	to       SubjectType
	negative bool
}

func (s *Schema) validate() error {
	deps := map[SubjectType][]dependency{}
	same := map[SubjectType][]dependency{} // computed usersets only
	var all []SubjectType                  // in a fixed order, so the same schema gives the same error
	for _, typ := range s.Types() {
		for _, name := range sortedKeys(s.types[typ]) {
			d, from := s.types[typ][name], SubjectType{typ, name}
			if err := s.validateRelation(typ, d); err != nil {
				return err
			}
			all = append(all, from)
			collectDeps(s, typ, d, d.Rule, false, func(dep dependency, computed bool) {
				deps[from] = append(deps[from], dep)
				if computed {
					same[from] = append(same[from], dep)
				}
			})
		}
	}
	for _, from := range all {
		if reaches(same, from, from, map[SubjectType]bool{}) {
			return fmt.Errorf("schema: %s is computed from itself", from)
		}
	}
	// Checks answer "no" for a question that is already being asked further
	// up (a group that contains itself). That is right as long as more tuples
	// can only mean more yes. An exclusion turns a no into a yes, so nothing
	// that is removed may lead back to the relation it is removed from.
	for _, from := range all {
		for _, d := range deps[from] {
			if d.negative && (d.to == from || reaches(deps, d.to, from, map[SubjectType]bool{})) {
				return fmt.Errorf("schema: %s excludes %s, which depends on %s again", from, d.to, from)
			}
		}
	}
	return nil
}

func sortedKeys(m map[string]*RelationDef) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func (s *Schema) validateRelation(typ string, d *RelationDef) error {
	at := fmt.Sprintf("schema: %s#%s", typ, d.Name)
	for _, a := range d.Accepts {
		if s.types[a.Type] == nil {
			return fmt.Errorf("%s accepts unknown type %s", at, a.Type)
		}
		if a.Relation != "" && s.types[a.Type][a.Relation] == nil {
			return fmt.Errorf("%s accepts unknown relation %s", at, a)
		}
	}
	var err error
	hasThis := false
	d.Rule.walk(func(r *Rule) {
		switch {
		case err != nil:
		case r.Op == OpThis:
			hasThis = true
		case r.Op == OpComputed && s.types[typ][r.Relation] == nil:
			err = fmt.Errorf("%s uses unknown relation %s", at, r.Relation)
		case r.Op == OpTupleTo:
			err = s.validateArrow(at, typ, r)
		}
	})
	switch {
	case err != nil:
		return err
	case hasThis && len(d.Accepts) == 0:
		return fmt.Errorf("%s uses this but accepts no subjects", at)
	case !hasThis && len(d.Accepts) > 0:
		return fmt.Errorf("%s accepts subjects but its rule never uses this", at)
	}
	return nil
}

// validateArrow checks a->b: a must be stored links to plain objects, and
// every type it can link to must have b.
func (s *Schema) validateArrow(at, typ string, r *Rule) error {
	link := s.types[typ][r.Tupleset]
	if link == nil {
		return fmt.Errorf("%s follows unknown relation %s", at, r.Tupleset)
	}
	if link.Rule.Op != OpThis || link.acceptsUsersets() {
		return fmt.Errorf("%s follows %s, which must hold plain objects only", at, r.Tupleset)
	}
	for _, a := range link.Accepts {
		if s.types[a.Type] != nil && s.types[a.Type][r.Relation] == nil {
			return fmt.Errorf("%s asks for %s#%s, which does not exist", at, a.Type, r.Relation)
		}
	}
	return nil
}

func collectDeps(s *Schema, typ string, d *RelationDef, r *Rule, negative bool, add func(dependency, bool)) {
	switch r.Op {
	case OpThis:
		for _, a := range d.Accepts {
			if a.Relation != "" {
				add(dependency{a, negative}, false)
			}
		}
	case OpComputed:
		add(dependency{SubjectType{typ, r.Relation}, negative}, true)
	case OpTupleTo:
		for _, a := range s.types[typ][r.Tupleset].Accepts {
			add(dependency{SubjectType{a.Type, r.Relation}, negative}, false)
		}
	}
	for i, c := range r.Children {
		collectDeps(s, typ, d, c, negative || r.Op == OpExclude && i == 1, add)
	}
}

func reaches(deps map[SubjectType][]dependency, from, to SubjectType, seen map[SubjectType]bool) bool {
	for _, d := range deps[from] {
		if d.to == to {
			return true
		}
		if !seen[d.to] {
			seen[d.to] = true
			if reaches(deps, d.to, to, seen) {
				return true
			}
		}
	}
	return false
}

// findNestable starts with every relation that is used as a userset and
// removes those that need more than membership, until nothing changes.
func (s *Schema) findNestable() {
	s.nestable = map[SubjectType]bool{}
	for _, rels := range s.types {
		for _, d := range rels {
			for _, a := range d.Accepts {
				if a.Relation != "" {
					s.nestable[a] = true
				}
			}
		}
	}
	for changed := true; changed; {
		changed = false
		for st := range s.nestable {
			d := s.types[st.Type][st.Relation]
			ok := d.Rule.Op == OpThis
			for _, a := range d.Accepts {
				ok = ok && (a.Relation == "" || s.nestable[a])
			}
			if !ok {
				delete(s.nestable, st)
				changed = true
			}
		}
	}
}
