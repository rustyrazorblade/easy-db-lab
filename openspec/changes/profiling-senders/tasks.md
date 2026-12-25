## 1. Confirm the pinned Alloy

- [x] 1.1 (judgement) Against a `grafana/alloy:v1.20.0` container: confirm that `import.file` loads a `declare` module and that the component API shows its exports; that the pod meta labels survive `discovery.process`'s join (record the file and line of the join code); and how `config.alloy` runs outside a pod (in-cluster env, and whether `pyroscope.ebpf` needs privileges).  Record each in the PR.  If the meta labels do not survive the join, apply the L1 fallback.  On a db node of a cluster from the current AMI, record five consecutive pass start times from `journalctl -u edl-profiling-reconcile.service` in the PR (L3)

## 2. Alloy (L1)

- [x] 2.1 (judgement) `configuration/pyroscope/process-names.alloy` (rules 1 to 4, the JVM table); `config.alloy` imports it and feeds `ebpf_targets` from it; `AlloyProcessNamesIntegrationTest` (static and real-discovery cases)
- [x] 2.2 (mechanical) `PyroscopeManifestBuilder`: the ConfigMap holds `process-names.alloy`; the golden manifest; `PyroscopeManifestBuilderTest`
- [x] 2.3 (judgement) `AlloyConfigIntegrationTest` on `SharedK3s`

## 3. Senders (L2, L3)

- [x] 3.1 (judgement) `edl_patch_pyroscope`: the pod label, `EDL_NODE_NAME`, `$setElementOrder/env`, the `hostname` and `profiler` labels; `PyroscopePatchIntegrationTest`
- [x] 3.2 (mechanical) `edl-profiling-reconcile`: `profiler=asprof`; its shell test; `AccuracySec=1s` in `edl-profiling-reconcile.timer` (L3); label issue #1379 (profiling services, plus the shared profiling base) `requires-ami-bake`

## 4. Dashboards (L4)

- [x] 4.1 (judgement) Through the `dashboard-editor` agent: the `profiler` variable on the CPU selectors of `dashboards/observability/profiling.json` (its alloc, lock and wall panels pin `profiler="asprof"`) and on every selector of `dashboards/cassandra/profile-comparison.json` (L4), deployed and read back from Grafana

## 5. Docs

- [x] 5.1 (mechanical) `docs/user-guide/profiling.md` (the labels, the dashboards' `profiler` variable), `configuration/CLAUDE.md` and the `observability-stack` skill (the labels, the module)

## 6. Proof

- [x] 6.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [x] 6.2 (judgement) This change's real-cluster QA on its PR, after the db AMI bake; put the commands, output and the dataset and bytes rows in the PR

## 7. Follow-up fixes (#1412, #1413)

- [ ] 7.1 (judgement) `asprofEventLabel` and `ProfilingConfig.asprofEvent`; the reconciler's form check, chunk name and `asprof_event` upload label, with their tests (L5); db AMI bake
- [ ] 7.2 (judgement) Through the `dashboard-editor` agent: `asprof_event!="wall"` on every async-profiler CPU selector (L5)
- [ ] 7.3 (judgement) The first-install gate in the kit library and the presto and trino kits; `kit-lib.test.sh` and `PyroscopePatchIntegrationTest` (L6)
- [ ] 7.4 (mechanical) `docs/user-guide/profiling.md`, `docs/development/kits.md`, `configuration/CLAUDE.md` and the `observability-stack` skill

