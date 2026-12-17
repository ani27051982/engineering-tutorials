// Command demo runs the Template Method lesson and prints each step.
//
// DataExporter.Export fixes the order of the steps (open, header, rows,
// footer, close); each ExportFormat only fills in the hooks. The demo exports
// the same rows as CSV, CSV without a header and a Markdown table, prints the
// steps that ran, and shows the row-width and unknown-format errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/templatemethod/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/templatemethod"
)

func main() {
	fmt.Println("== Template method ==")
	columns := []string{"sku", "name", "price"}
	// The second row needs CSV quoting and Markdown escaping.
	rows := [][]string{{"A1", "Pen", "1.50"}, {"B2", `Notebook, "A5" | ruled`, "3.20"}}

	for _, format := range []string{"csv", "csv_no_header", "markdown"} {
		ex, _ := templatemethod.NewExporter(format, columns)
		res, _ := ex.Export(rows)
		// Steps shows the fixed skeleton; a hook that returns nothing is skipped.
		fmt.Printf("%s steps %v:\n", format, res.Steps)
		for _, line := range res.Lines {
			fmt.Printf("  %s\n", line)
		}
	}

	// Edge case: no rows still runs the skeleton; Markdown says "0 rows".
	md, _ := templatemethod.NewMarkdownTableExporter(columns)
	empty, _ := md.Export(nil)
	fmt.Printf("markdown Export(no rows) -> steps %v, last line %q\n", empty.Steps, empty.Lines[len(empty.Lines)-1])

	csv, _ := templatemethod.NewCSVExporter(columns, true)
	if _, err := csv.Export([][]string{{"only", "two"}}); err != nil {
		fmt.Printf("Export(short row) -> error: %v\n", err)
	}
	if _, err := templatemethod.NewExporter("xml", columns); err != nil {
		fmt.Printf("NewExporter(xml) -> error: %v\n", err)
	}
	if _, err := templatemethod.NewExporter("csv", nil); err != nil {
		fmt.Printf("NewExporter(csv, no columns) -> error: %v\n", err)
	}
}
