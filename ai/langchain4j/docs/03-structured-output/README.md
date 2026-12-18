# 03-structured-output

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson03_structuredoutput/`
Entry point: `StructuredOutputDemo`

## What it is

An AI service method can return a record, an enum, a `boolean`, a number, a `List<String>`, a
`List<Record>` or `Result<T>` of any of them. LangChain4j tells the model what shape to produce and
parses the reply. It has **two ways** to tell the model, and which one it picks decides what can go
wrong:

| Model capability | How the shape is sent | Parsing |
|---|---|---|
| `RESPONSE_FORMAT_JSON_SCHEMA` in `supportedCapabilities()` | A JSON schema in `ChatRequest.responseFormat()`; the provider enforces it | JSON |
| Not supported | Text appended to the user message: "You must answer strictly in the following JSON format: ..." | best effort |

## Why it matters

Extraction (emails into tickets, invoices into line items) is one of the most common production
uses of LLMs, and its failures are quiet: a field silently `null`, an enum the model invented, a
description the model never saw. Knowing which path your model takes tells you which of those to
test for.

## How the code works

`TicketModel` defines `Ticket(Customer, Category, Priority, List<LineItem>, summary)` with
`@Description` on the class, on fields and on enum constants. `TicketExtractor` has one method per
return type. `StructuredOutputs.model(boolean jsonSchemaCapable)` builds the same fake with or
without the schema capability, so the same email goes through both paths.

`SchemaPrinter` turns LangChain4j's `JsonSchema` into a plain map (`JsonSchemas.jsonSchemaFrom`
under the hood); the regression suite pins it in `03-ticket-schema.json`, and the text instructions
in `03-ticket-text-instructions.txt`.

```
record:        Ana Lima / ORDER / HIGH / 2 items
response fmt:  JSON schema=Ticket
List<record>:  [LineItem[product=Aero Helmet, quantity=1, unitPrice=89.9], ...]
no schema cap: instructions appended -> You must answer strictly in the following JSON format: {
no schema cap: List<record> fails with IllegalStateException
```

## Gotchas

All of these are pinned in `regression/NamedRegressionTest`.

- **`List<Record>` needs the JSON schema path.** Without the capability the service throws
  `IllegalStateException` when it builds the format instructions, before any model call. Wrap the
  list in a record (`record LineItems(List<LineItem> items)`) if your model has no schema support.
- **Enum constant descriptions are often dropped.** They reach the model only when the enum is the
  method's return type and the model gets text instructions ("REPAIR - a bike or part that needs
  fixing"). As a record field, or in any JSON schema, only the constant names are sent. Put the
  meaning in the field's `@Description` instead.
- **Nothing is `required` in the generated schema.** A model may omit any field and you get `null`.
  Validate after parsing (or use an output guardrail, lesson 09).
- **Text instructions leak Java class names** ("type: com.tutorials...TicketModel$Customer"). Harmless
  for the model, but they end up in logs and prompts you might show users.
- **Chatty answers do not parse.** "Yes, it is urgent because..." into `boolean`, or "The category
  is REPAIR." into an enum, both fail with `OutputParsingException`. Catch it, and keep prompts for
  scalar return types strict.
- **Lists of strings come back wrapped** (`{"values": [...]}`) on the schema path, because most
  providers only accept an object at the root.

## How to run

```bash
make run-all     # or:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson03_structuredoutput.StructuredOutputDemo
mvn test -Dgroups=unit -Dtest=StructuredOutputTest
```
