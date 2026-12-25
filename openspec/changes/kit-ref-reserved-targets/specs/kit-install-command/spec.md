## ADDED Requirements

### Requirement: Reserved kit names are refused

`kit install` SHALL refuse the kit names `cassandra` and `opensearch` in any letter case, for `--kit`, for the name of the kit being installed (a packaged or kit-source kit), and for every kit-ref and extension value that is not a reserved value, with the message `Invalid kit name '<value>': reserved for the cluster's built-in datastore`. Kit-ref resolution SHALL apply the same refusal to an installed-kit value. `cleanup --kit`, `kit uninstall` and `platform create-pvs` SHALL apply only the plain kit-name rule. A kit-ref value equal to a reserved name in lowercase SHALL instead resolve as a reserved datastore.

#### Scenario: Installing a kit named cassandra fails
- **WHEN** `kit install --from ./tpl --kit cassandra` runs
- **THEN** the command fails with the reserved-name message and writes nothing

#### Scenario: Case variant refused
- **WHEN** `kit install --from ./tpl --kit Cassandra` runs
- **THEN** the command fails with the reserved-name message

#### Scenario: A source kit named with a reserved name is refused
- **WHEN** a kit source holds a kit named `OpenSearch` and `kit install OpenSearch` runs
- **THEN** the command fails with the reserved-name message and writes nothing

#### Scenario: A refusal shows only its message
- **WHEN** `kit install` refuses a reserved kit name, an invalid instance name or a kit-ref target that lacks what the kit needs
- **THEN** the user sees the refusal message alone, with no exception class before it
- **AND** the command exits non-zero

#### Scenario: Reserved value as a kit-ref is accepted
- **WHEN** `kit install temporal --target cassandra --visibility postgres` runs
- **THEN** the `--target` value is not rejected as a kit name

#### Scenario: Cleanup of the built-in Cassandra data keeps the directories the next start and the log collector use
- **WHEN** `cleanup --kit cassandra` runs on a cluster with db nodes
- **THEN** each db node deletes everything inside `/mnt/db1/cassandra` and `/mnt/db1/cassandra/logs`, but never either directory, because the otel-collector mounts `logs` as a hostPath
- **AND** both directories end owned by `cassandra:cassandra` with mode `755`, and every directory node setup makes inside the data directory (`artifacts`, `import`, `logs/sidecar`, `saved_caches`, `profiles`, `stress`, `tmp`) exists again with the owner and mode node setup gives it
- **AND** the next `cassandra start` can use it, because the cassandra user cannot make a directory under the root-owned `/mnt/db1`
- **AND** `cleanup` does not refuse to run while Cassandra runs

### Requirement: Kit instance names are DNS labels

`kit install` SHALL refuse, before it writes anything, a kit name that is not a DNS-1123 label of at most 53 characters (lowercase letters, digits and `-`, starting with a letter and ending with a letter or digit), at the same points as the reserved-name refusal, and SHALL refuse a composed instance name (`<kit>-<target>`, `<kit>-<extension>`) that is not one. The message SHALL name the value and the rule, and SHALL suggest a DNS-label rename of the value (lowercased, other characters replaced with `-`, leading non-letters dropped, cut to 53 characters) when that rename is a valid, unreserved name. `cleanup --kit`, `kit uninstall` and `platform create-pvs` SHALL keep the plain kit-name rule. Every packaged kit SHALL install under its own name and every default instance name.

#### Scenario: A capital letter or an underscore is refused
- **WHEN** `kit install --from ./tpl --kit Temporal-Pg` or `--kit my_kit` runs
- **THEN** the command fails with a message naming the value and the DNS label rule, and writes nothing

#### Scenario: The refusal suggests a rename
- **WHEN** `kit install --from ./tpl --kit My_Kit` runs
- **THEN** the message ends with `Rename it, for example to 'my-kit'`

#### Scenario: A composed instance name over 53 characters is refused
- **WHEN** a bench kit is installed with a `--target` value that makes `<kit>-<target>` 54 characters long
- **THEN** the command fails with a message naming the composed name and the rule, and writes nothing

#### Scenario: An older directory is still removable
- **WHEN** the workspace holds a kit installed as `My_Kit` and `kit uninstall My_Kit` runs
- **THEN** the name passes the plain rule and the kit is removed
