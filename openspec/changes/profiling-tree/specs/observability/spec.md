## ADDED Requirements

### Requirement: profiling tree prints the hot call paths

`profiling tree` SHALL print the merged call tree for the filters as an indented text tree, each line with `TOTAL%`, `SELF%` and the full function name.  The branches of a frame below `--min-percent` of the total (default 1) SHALL fold into one `… N smaller branches (x.x%)` line.  A chain of frames that each have exactly one child at the same total SHALL fold into one `… N frames …` line, followed by the last frame of the chain.  `--limit` SHALL cap the printed lines (default 60, at most 5,000).  `--json` SHALL give the folded tree as nested nodes.

#### Scenario: A deep Java profile
- **GIVEN** a CPU profile of a Java service whose stacks are 60 to 100 frames deep
- **WHEN** the user runs `profiling tree --service cassandra`
- **THEN** the tree prints in a few dozen lines, with the small branches and the single-child chains folded

#### Scenario: A higher cutoff
- **WHEN** the user runs `profiling tree --min-percent 5`
- **THEN** every branch below 5% of the total is folded

### Requirement: profiling tree focuses on one function

`profiling tree --focus <text>` SHALL match function names by substring, and a name equal to the text SHALL win.  With one match it SHALL print two trees: the callers of the function up to the roots, and its callees below it, both folded by the same rules.  A text that matches more than one function SHALL fail and list the matches.  A text that matches none SHALL fail.

#### Scenario: A unique match
- **WHEN** the user runs `profiling tree --focus` with a substring of one function's name
- **THEN** the callers of that function and its callees are printed

#### Scenario: Two matches
- **WHEN** the text given to `--focus` matches two functions
- **THEN** the command fails and lists both
