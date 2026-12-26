## Context

Five senders write profiles to Pyroscope `grafana/pyroscope:2.3.1` on the control node.  Checked against the sender source and our configuration at c1195f246.  The table is the state before this change; L1 to L3 and L2b change it:

| Sender | Where | `service_name` today | Other labels | Type IDs |
|---|---|---|---|---|
| Alloy 1.20.0 `pyroscope.ebpf` (`config.alloy`), every node | every discovered process | pod: `<namespace>/<container>`; host process: `unspecified` | `hostname` (from `spec.nodeName`), `cluster`; pods add `namespace`, `pod`, `container` | `process_cpu:cpu:nanoseconds:cpu:nanoseconds` |
| `edl-profiling-reconcile` (async-profiler JFR), only while `cassandra profile start` runs, on the hosts it names | db nodes | `cassandra` | `hostname` (`$(hostname)`), `cluster` | what the session samples |
| Pyroscope Java agent (`edl_patch_pyroscope`), presto and trino only | coordinator and worker pods | `presto` / `trino` | `cluster`, `component`; no `hostname` | cpu, alloc, lock |
| Pyroscope Java agent (`StressJobManifestBuilder`), the stress Job | the stress pod, on an app node | `cassandra-easy-stress` | `cluster`, `job_name`; no `hostname` | cpu, alloc, lock |
| Pyroscope Java agent (`SidecarManifestBuilder`), the Cassandra Sidecar DaemonSet | one pod per db node | `cassandra-sidecar` | `hostname` (`$(NODE_NAME)`, `spec.nodeName`), `cluster` | cpu, alloc, lock |
| Pyroscope Java agent (`EMRProvisioningService`), Spark on EMR, no Alloy there | driver and executor JVMs | `spark-<job>` (`PYROSCOPE_APPLICATION_NAME`) | `hostname` (`$(hostname -s)`, `PYROSCOPE_LABELS` in `spark-env`), `cluster` | cpu, alloc, lock |

So a merge of every service counts Cassandra twice (eBPF as `unspecified`, async-profiler as `cassandra`), and each Java-agent pod twice (eBPF as `<namespace>/<container>`, the agent by its application name).  Alloy's `discovery.process` skips a process whose executable it cannot read (`discover.go`, `continue` after the error), so no eBPF target lacks `__meta_process_exe`.

## Goals / Non-Goals

Goals: the `profiler` and `hostname` labels, the process names, one name per Java-agent pod, the dashboards' profiler variable.
Non-goals: the read commands (later changes), any retention or deletion.

## Decisions

**L1. The naming module.**  `configuration/pyroscope/process-names.alloy` is a `declare "edl_process_names"` module with one argument, `targets`, and one export, `output`: a `discovery.relabel` over the joined process targets.  `config.alloy` imports it with `import.file` at the DaemonSet's mount path (`/etc/alloy/process-names.alloy`), feeds it `discovery.process.all.targets`, and feeds its output to `ebpf_targets`.  The rules, in order:

1. Pod label: source `__meta_kubernetes_pod_label_easydblab_profile_service` (Alloy's sanitized name of `easydblab/profile-service`), regex `(.+)`, target `service_name`.  The regex needs one character, so a pod without the label keeps its `<namespace>/<container>` name.
2. Host JVM daemons: one block, a table of main class to name, with a comment that it lists host-run JVM daemons, so a second daemon is one line.  The kernel appends ` (deleted)` to the exe of a process whose binary was replaced after it started (a package upgrade), so rule 2 allows it after `/java` and rule 3 strips it (`([^/]+?)(?: \(deleted\))?`).  Each entry reads `service_name`, `__meta_process_exe` and `__meta_process_commandline` joined by `;`, with the regex `;[^;]*/java;.*org\.apache\.cassandra\.service\.CassandraDaemon.*` for Cassandra.  The empty first field means no pod named the process (relabel regexes are anchored).  The exe must end in `/java`, so a `pgrep -f` or `grep` that names the class is not named `cassandra`.
3. Any other host process: source `service_name` and `__meta_process_exe` joined by `;`, regex `;(?:.*/)?([^/]+)`, replacement `$1` (`clickhouse-server`, `sshd`).
4. `profiler="ebpf"` on every target.

Rule 1 runs after the join, so it needs the pod's meta labels to survive `discovery.process`'s join.  Task 1.1 confirms that in Alloy 1.20.0's join code and records the file and line.  If they do not survive, the rule moves to `kubernetes_pods` (before the join), where it writes `service_name` directly, and the module tests feed it the same way.

*Alternative:* keep the rules inline in `config.alloy`.  Rejected: Alloy never parses `config.alloy` in a test today (it is checked as text and applied as a ConfigMap), so inline rules are first tested on a real cluster.

**L2. The Java agent.**  `edl_patch_pyroscope` adds, in one strategic merge patch:

- the pod template label `easydblab/profile-service=<app>`;
- an env `EDL_NODE_NAME` from `spec.nodeName`, and `hostname=$(EDL_NODE_NAME),profiler=asprof` in `-Dpyroscope.labels`;
- a `$setElementOrder/env` directive that lists `EDL_NODE_NAME` before `JAVA_TOOL_OPTIONS`.

Kubernetes expands `$(EDL_NODE_NAME)` only when the variable comes earlier in the container's env.  Measured on K3s 1.35 (task 3.1): a strategic merge puts the patch's env entries first, in the order the patch lists them, and keeps the container's other entries after them.  So the patch lists `EDL_NODE_NAME` before `JAVA_TOOL_OPTIONS`, and that list order is what sets the merged order; a patch that lists `JAVA_TOOL_OPTIONS` first, with no directive, gives the literal `$(EDL_NODE_NAME)`.  The `$setElementOrder/env` directive guards the order: with it, a patch that lists the entries the wrong way round is rejected by the API server instead of merging.  The K3s test (below) proves the merged order on both shapes.  The node name is the value Alloy's `hostname` carries.

**L2b. The tool's own Java-agent pods and Spark.**  The stress Job and the sidecar DaemonSet are built in Kotlin, so they get the same labels from `Constants.PyroscopeJavaAgent` (`PROFILER_LABEL`, `PROFILE_SERVICE_POD_LABEL`): `profiler=asprof` in `-Dpyroscope.labels`, `hostname=$(VAR)` from a `spec.nodeName` env defined before the agent's options env (the stress pod's `K8S_NODE_NAME`, the sidecar's `NODE_NAME`), and the pod template label `easydblab/profile-service=<the agent's application name>`.  Spark on EMR adds `profiler=asprof` to `PYROSCOPE_LABELS`, which already carries `hostname=$(hostname -s)`; EMR runs no Alloy, so it needs no pod label.

**L3. async-profiler.**  `edl-profiling-reconcile` sends `cassandra{hostname=…,cluster=…,profiler=asprof}`.  It is baked into the db AMI, so the issue takes `requires-ami-bake`.  Its `hostname` is `$(hostname)`; the services QA checks that it equals the node name (three hosts for three db nodes, not six).

The same bake adds `AccuracySec=1s` to `packer/cassandra/services/edl-profiling-reconcile.timer`.  With systemd's default of 1 min, an `OnUnitActiveSec=60s` elapse can slip to the next aligned point, 120 s after the last pass.  At 6 chunks a pass the uploader then falls behind the 15 s loop, and the reads' `UPLOAD_LAG_SECONDS` (`profiling-reads` E2) is wrong.  Task 1.1 measures the real interval before the change; the QA measures it after.

**L4. The dashboards.**  After L1 to L3, both profilers write `service_name="cassandra"` (and `presto`, `trino`), and the two Pyroscope dashboards select on `service_name` with no `profiler` matcher (`dashboards/observability/profiling.json`, six selectors; `dashboards/cassandra/profile-comparison.json:213,227,263,299`).  Each gets a custom `profiler` variable, values `asprof` and `ebpf`.  eBPF writes only the CPU type, so the variable goes only where both profilers write:

- `profiling`: `profiler="$profiler"` on the CPU selectors only, default `ebpf` (every node has it).  The alloc, lock and wall panels (`memory:alloc_in_new_tlab_bytes…`, `mutex:delay…`, `block:contentions…`, `wall:wall…`) pin `profiler="asprof"`, because only asprof writes those types; with the variable they would be empty at the default.
- `profile-comparison`: `profiler="$profiler"` on every selector, default `asprof` (it compares async-profiler sessions, and its type variable lists CPU too).  The `dashboard-editor` agent makes the change, deploys it, and reads it back from Grafana.

**L5. The async-profiler event (#1412).**  Pyroscope's jfr-parser v0.18.0 (`pprof/parser.go:92`) adds a wall-only upload's RUNNABLE wall samples to `process_cpu`.  Measured on EC2 (JDK 21, async-profiler 4.5, 60 s): a `-e wall` chunk with 0 execution samples gave 48 s of `process_cpu` for a process that used 241 s.  So each upload carries `asprof_event`, and the CPU selectors exclude `wall`.  The CLI derives the event from the session's arguments with `WallClockExclusivity`'s parser (`asprofEventLabel`: `wall` when the session records wall-clock samples, else the `-e`/`--event`/`event=` name, else `cpu`; characters outside `[A-Za-z0-9_.]` become `_`) and writes it to the desired-state document as `asprofEvent`, so the node holds no second parser.  The reconciler refuses a document whose `asprofEvent` is missing or outside that set, and writes it into the chunk name (`cassandra-%p-%t-e_<event>.jfr`); `upload_chunk` reads it back from the name, so a chunk of the previous session uploads with its own event after a mode switch.  A chunk name with no `-e_` uploads as `unknown`.  The Java agents send no `asprof_event`; an absent label passes `!="wall"`.  In `profile-comparison` the matcher applies only when the type variable is CPU, since the wall type must still show a wall session.

**L6. The first install of a Java-agent kit (#1413).**  The presto chart 0.4.0 (its latest release) has no value for pod labels, pod annotations or a hostPort, so the label cannot be set at `helm install`.  Instead, the install adds the nodeSelector `easydblab/awaiting-profiler-patch=true` to each gated component whose deployment `<release>-<component>` does not exist or lacks the `easydblab/profile-service` pod-template label; no node has it, so those pods stay Pending and never run.  The deployment, not the release, is the test: a rerun after a first start that failed before the patch finds the release but an unlabelled deployment, and gates it again.  Only a NotFound (`kubectl get --ignore-not-found` prints nothing) counts as absent; any other kubectl error prints and fails the script, since guessing either way runs unlabelled pods or holds patched ones back.  `edl_replace_hostport_pod` skips a deployment the install gated.  `edl_patch_pyroscope` removes the key in the same patch that adds the label, the agent and the hostPorts, so it is one rollout.  A later `helm upgrade` (the catalog hooks) of a patched deployment does not pass the gate, and helm's three-way merge keeps the live patch, as it kept the label and env before.  *Alternative:* the chart values, used where a chart has them (Trino has `coordinator.labels`).  Rejected: Presto cannot use them, and one mechanism for both kits is simpler.

## Risks / Trade-offs

- Each distinct executable name is a new `service_name`, so a new Pyroscope v2 dataset per name in each segment it appears in.  The key is the name, not the host, and `discovery.process` refreshes every 60 s, so short-lived commands are mostly never targets.  QA records the count and the bytes written per hour.
- A data point that an older sender wrote has no `profiler` label; the reads treat it as profiler unknown (`profiling-reads`).

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Container tests poll with `pollUntilOrThrow`; no fixed sleeps.

| Test | Tier | Control |
|---|---|---|
| `AlloyProcessNamesIntegrationTest` (Alloy 1.20.0 container), static targets fed to the module, output read through Alloy's component API: a target with the sanitized pod meta label gets that name; a pod target without it keeps `<namespace>/<container>`; exe `/usr/bin/java` with a CassandraDaemon commandline gives `cassandra`; an exe with the kernel's ` (deleted)` suffix keeps its rule (`/usr/bin/java (deleted)` with the CassandraDaemon commandline gives `cassandra`, `/usr/bin/clickhouse-server (deleted)` gives `clickhouse-server`); exe `/usr/bin/pgrep` with the same commandline gives `pgrep`; exe `/usr/bin/clickhouse-server` gives `clickhouse-server`; a pod-named Java process keeps its pod name; every target has `profiler="ebpf"` | integration | regex `(.*)` in rule 1 (the unlabelled pod is renamed `java`); drop the `;` guard (the pod target is renamed) |
| Same class, real discovery: the module fed by a `discovery.process` in the same container.  The test copies `/bin/sh` to `/tmp/jvm/java` and runs `/tmp/jvm/java -c 'sleep 600 & wait' org.apache.cassandra.service.CassandraDaemon`, so the shell stays the process (a shell execs the last simple command of `-c`).  Before the module assertion it asserts that `/proc/<pid>/exe` is `/tmp/jvm/java`.  The `alloy` process gets `service_name="alloy"`; the fake JVM gets `cassandra` | integration | rename `__meta_process_exe` in the module (both fall through unnamed) |
| `AlloyConfigIntegrationTest` (Alloy 1.20.0 + `SharedK3s`): the `config.alloy` and `process-names.alloy` that `PyroscopeManifestBuilder` renders, mounted at `/etc/alloy`.  In-cluster env from K3s: `KUBERNETES_SERVICE_HOST`/`PORT`, a service account token and CA at the standard path, `HOSTNAME` the K3s node.  Asserts: the config loads; the import and the module's components are healthy; a pod in the test's namespace with `easydblab/profile-service=x` appears in `kubernetes_pods`' output with the sanitized meta label | integration | a wrong import path (the config does not load) |
| `PyroscopePatchIntegrationTest` (its own K3s container from `SharedK3s.newContainer`, because the function patches `default`): two busybox deployments, one whose container sets one other env var, one whose container already sets `JAVA_TOOL_OPTIONS`.  The real `edl-kit-lib.sh` runs `edl_patch_pyroscope` against each, from a container with bash and kubectl on the K3s network.  Asserts for both: the pod template label; `EDL_NODE_NAME` before `JAVA_TOOL_OPTIONS` in the merged env; `kubectl exec … printenv JAVA_TOOL_OPTIONS` holds `hostname=<node name>,profiler=asprof` and no `$(` | integration | list `JAVA_TOOL_OPTIONS` before `EDL_NODE_NAME` with no directive (both shapes fail the order check); drop `EDL_NODE_NAME` |
| `edl-profiling-reconcile.test.sh`: the ingest name carries `profiler=asprof` | shell | drop the label |
| `JavaAgentPodLabelsTest`: over every Kotlin-built Java-agent pod template (stress Job, sidecar DaemonSet), the agent's labels hold `profiler=asprof` and `hostname=$(VAR)`, `VAR` comes from `spec.nodeName` before the agent's env, and the pod's `easydblab/profile-service` equals the agent's application name | unit | drop `profiler=asprof` from the stress labels; drop the sidecar pod label |
| `EMRProvisioningServiceTest`: `PYROSCOPE_LABELS` is `hostname=$(hostname -s),cluster=…,profiler=asprof` | unit | drop the label |
| `AsprofEventTest`: `-e cpu`, no arguments, `-e wall`, a bare `--wall`, `--wall 10ms`, `event=wall`, `-e itimer`, `--event=cycles`, a Java method name, a character outside the set, `--alloc 512k` alone (`alloc`), `--lock 10ms` alone (`lock`) | unit | remove each rule (its case fails) |
| `edl-profiling-reconcile.test.sh`: the `-f` path carries `-e_<asprofEvent>`; a `-e_wall` chunk uploads `asprof_event=wall` while the document says `cpu`; a name with no `-e_` uploads `unknown`; a missing or malformed `asprofEvent` is `config_unreadable` | shell | read the event from the document in `upload_chunk` (the switch case fails); drop the form check |
| `kit-lib.test.sh`, a table of coordinator and worker states: an absent or unlabelled deployment is gated, a labelled one is not; a read error other than NotFound fails with kubectl's message and runs no helm; the hostPort replace is skipped only for a gated deployment | shell | gate every install; never gate; treat any read failure as absent |
| `presto-trino-scripts.test.sh`: a first install of each kit (deployments absent) gates the coordinator and the worker and neither deletes a pod nor waits on a rollout | shell | drop `coordinator worker` from a kit's call |
| `PyroscopePatchIntegrationTest`, gated: a deployment with the gate stays Pending; after the patch the template has no gate key and the label, and the pod runs | integration | leave the gate out of the patch |
| `kit-lib.test.sh`: `edl_patch_pyroscope` refuses an app that is not a K8s label value, by name, without patching | shell | remove the check |
| `PyroscopeManifestBuilderTest`: the ConfigMap holds both files, and the DaemonSet mounts them at `/etc/alloy` (golden manifest) | unit | leave out `process-names.alloy` |

Task 1.1 confirms how the Alloy container runs `config.alloy` outside a pod.  If `pyroscope.ebpf` cannot build without privileges, the config test runs the container privileged; it never removes the component from the config under test.

## QA for this change (on its PR)

A cluster built from this branch (db AMI baked from it): 3 db, 2 app, control, tagged so the off-hours shutdown skips it; Cassandra under the stress job, a `cassandra profile start` session, the trino and presto kits.  Read Pyroscope's `LabelValues` for `service_name` and `profiler` from the control node.  Pass when:

- `cassandra` has `profiler` values `ebpf` and `asprof`, and exactly three `hostname` values, the node names; host processes are named by their process; `unspecified` is absent.
- `presto` and `trino` have `ebpf` and `asprof`, with their app nodes as `hostname`; no `default/<container>` name is left for them.
- The two dashboards read back with the `profiler` variable; with `profiler=asprof`, the Cassandra flame graph total matches the async-profiler data alone.
- With each dashboard's defaults, every panel that showed data before this change still shows data (the alloc, lock and wall panels of `profiling` included).  The PR lists each panel.
- Five consecutive `edl-profiling-reconcile.service` starts in `journalctl` on a db node are 60 s apart, within 2 s.
- Recorded: the distinct `service_name` count, and the profile bytes written in one hour (the growth of the cluster's Pyroscope prefix), before and after this change on the same shape.
