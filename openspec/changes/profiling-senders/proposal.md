## Why

Issue #1379 (profiling services, plus the shared profiling base), part of epic #1045 (profiling command group for fast profile reads).  The `profiling` reads must read one profiler per process, so no time is counted twice.  Today the profile data cannot tell the profilers apart: no profile names its profiler, eBPF names the host Cassandra `unspecified`, and the Java agent sends no `hostname`.  This change fixes the labels at the senders, and the two Grafana profile dashboards that the new labels would otherwise make count twice.  It is the first of six changes: `profiling-senders`, `profiling-services`, `profiling-reads`, `profiling-top`, then `profiling-tree` and `profiling-diff`.

## What Changes

- Every profile carries `profiler`: `ebpf` from Alloy, `asprof` from async-profiler and from the Pyroscope Java agent.
- Alloy names a host process by its process: a host JVM daemon by its main class (Cassandra as `cassandra`), any other process by its executable's base name.
- A pod label, `easydblab/profile-service`, gives a Java-agent pod one `service_name` in both profilers.
- The Java agent sends `hostname`, the node name that Alloy already sends.
- The naming rules live in one Alloy module, `process-names.alloy`, that `config.alloy` imports, so a container test runs them.
- The `profiling` and `profile-comparison` Grafana dashboards get a `profiler` variable on every Pyroscope selector, so they do not merge both profilers.
- The Cassandra label change is in the db AMI, so this change needs a bake.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the profile sender labels and the profile dashboards' profiler choice.

## Impact

- Configuration: `configuration/pyroscope/config.alloy`, the new `configuration/pyroscope/process-names.alloy`, `PyroscopeManifestBuilder` (the ConfigMap holds both files) and its golden manifest.
- Senders: `configuration/edl-kit-lib.sh` (`edl_patch_pyroscope`), `packer/cassandra/bin/edl-profiling-reconcile` (AMI bake).
- Dashboards: `dashboards/observability/profiling.json`, `dashboards/cassandra/profile-comparison.json`.
- Docs: `docs/user-guide/profiling.md`, `configuration/CLAUDE.md`, the `observability-stack` skill.
- No Kotlin port, no command, no new dependency, no retention or deletion of stored data.
