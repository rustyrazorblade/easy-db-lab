## ADDED Requirements

### Requirement: Helm step wait and timeout

A `helm` step MAY set `wait` (boolean, default false) and `timeout` (a helm duration such as `15m`, interpolated). `wait: true` SHALL pass `--wait`. A set `timeout` SHALL pass `--timeout <value>` with or without `--wait`, because helm applies it to hooks either way. An unset `timeout` SHALL pass no `--timeout`.

#### Scenario: Timeout and wait reach helm
- **WHEN** a `helm` step declares `wait: true` and `timeout: 15m`
- **THEN** `helm upgrade --install` runs with `--wait --timeout 15m`

#### Scenario: Timeout without wait
- **WHEN** a `helm` step declares `timeout: 15m` and no `wait`
- **THEN** `helm upgrade --install` runs with `--timeout 15m` and without `--wait`

#### Scenario: Existing helm steps unchanged
- **WHEN** a `helm` step declares neither field
- **THEN** `helm upgrade --install` runs with neither `--wait` nor `--timeout`
