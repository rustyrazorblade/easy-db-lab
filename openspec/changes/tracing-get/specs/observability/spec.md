## ADDED Requirements

### Requirement: tracing get prints one trace as a folded span tree

`tracing get <trace-id>` SHALL print a header with the trace's duration, span count and service count, then an indented span tree.  Each line SHALL show the service, operation, duration, self time (the duration less the union of its children's time), host and an error mark.  Sibling spans with the same service and operation SHALL fold into one line with their count, p50 and max; their children SHALL merge and fold by the same rule.  `--no-collapse` SHALL turn the fold off.  `--min-duration` SHALL hide shorter spans and print how many it hid.  `--depth` SHALL cut the tree at a depth and print how many spans it cut.  `--attributes` SHALL add the span attributes.  `--critical-path` SHALL show only the chain that sets the trace's end: from the root, the child that ends last at each level.  The output SHALL be at most 200 lines unless `--max-lines` says otherwise; a cut tree SHALL say so and name the option that shows more.  `--json` SHALL print the tree in the documented `tracing.get.v1` schema.  An ID that is not 16 or 32 hex digits SHALL be a usage error.  A trace not found in the window SHALL exit non-zero, naming the window.  The command follows the requirement "Tracing commands read this cluster's traces".

#### Scenario: A fan-out folds
- **GIVEN** a trace whose root has 240 child spans of service `cassandra` and operation `read`
- **WHEN** the user runs `tracing get <id>`
- **THEN** the 240 spans print as one line such as `×240 cassandra read  p50 1.2ms  max 9ms`

#### Scenario: A large tree is cut
- **GIVEN** a trace whose folded tree has 512 lines
- **WHEN** the user runs `tracing get <id>`
- **THEN** 200 lines print, followed by a line saying 512 exist and naming `--max-lines`

#### Scenario: The critical path
- **WHEN** the user runs `tracing get <id> --critical-path`
- **THEN** only the chain of last-ending spans from the root is printed

#### Scenario: Unknown trace
- **WHEN** the user runs `tracing get` with an ID Tempo does not hold in the window
- **THEN** the command exits non-zero and suggests widening the window with `--since` or `--start`
