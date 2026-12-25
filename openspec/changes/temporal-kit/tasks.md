Every test task applies its control from the design's Test plan, sees the test fail, and reverts the control. This change starts after `kit-ref-reserved-targets` merges (it needs the helm step's `wait` / `timeout`).

## 1. Kit skeleton
- [ ] 1.1 (mechanical) Create `kits/temporal/kit.yaml` per D1: args, endpoints, capability, and the install/start/stop steps (`manifest` with `interpolate: true`, helm 1.10.0 with `wait: true` and `timeout: 15m`, the frontend `wait`, `helm-uninstall` and `delete` of both Services).
- [ ] 1.2 (mechanical) Add `TemporalKitTest.parsesKitYaml`, `helmStepPinsChartAndTimeout` and `nodePortManifestIsAManifestStep`.
- [ ] 1.3 (mechanical) Create `temporal-nodeport.yaml` (two Services, `-frontend-np` 30733 and `-web-np` 30808).

## 2. Values rendering
- [ ] 2.1 (judgement) Write the `values/` fragments (base, default-sql, default-cassandra, visibility-sql, visibility-opensearch) against chart 1.10.0 values.yaml: metrics, node selectors for server/admintools/web, schema `backoffLimit: 3` and `activeDeadlineSeconds: 840`, history shards.
- [ ] 2.2 (judgement) Write `bin/render-values.sh` with the D2 mode rules and failures, the D3 names (lowercased with `tr`, no bash 4 syntax), RF from the full host count, host lookup, the three-host trim for kit CQL targets, URL parsing and literal substitution. Use the kit shell lib.
- [ ] 2.3 (mechanical) Write `src/test/shell/temporal-render-values.test.sh` (including the 100-host case), register `testTemporalRenderValues` in build.gradle.kts and add it to `testScripts`. Register `testTemporalRenderValuesBash32` with `dockerExec` (not `tasks.register<Exec>`, not in `testScripts`), running the test file in the `bash:3.2` image; run it once on an EC2 test server and record the output in the PR (D3 gap note). The single run stays until #1396 (Run kit shell tests under bash 3.2 in CI) lands.

## 3. Integration test
- [ ] 3.1 (judgement) `TemporalKitIntegrationTest`: helm template for each mode (driver keys, schema Job, node selectors, Job limits), plus the K3s server-side dry run.

## 4. Observability
- [ ] 4.1 (mechanical) `metrics:` scrape job per D5. Add `OtelManifestBuilderTest.temporalPodScrapeKeepsInstanceAndComponents`.
- [ ] 4.2 (judgement) Build `dashboards/temporal.json` with the dashboard-editor agent, using metric names from a live cluster.
- [ ] 4.3 (mechanical) Produce METRICS.md (with the series count per service) and metrics-catalog.json with `bin/export-workload-metrics` from a live instance. Add `metricsMdMatchesCatalog`.

## 5. Docs
- [ ] 5.1 (mechanical) `README.md.template` with the gate commands, the store matrix, the requirement to start Cassandra on every db node (RF counts every db node), the version notes, the ferrosa caveat and the note that changing `--visibility` does not move history.
- [ ] 5.2 (mechanical) `docs/user-guide/kits/temporal.md` and the `docs/SUMMARY.md` entry. State that metrics go to Mimir.

## 6. Real-cluster validation
- [ ] 6.1 (judgement) Run the four combinations and both controls per the test plan. Record the results (ferrosa LWT and host lookup, PG 17, series count) in the PR and README.
