# Kits


When developing a new kit, the following is essential:

- Full integration with the observability stack.
- Use the open telemetry agant for JVM workloads
- Dashboards
- **Kits expose client ports through a NodePort Service** (range 30000-32767) on a fixed port no other kit uses — never `hostPort` or `hostNetwork`. `hostPort` depends on the CNI chaining the `portmap` plugin, and `hostNetwork` pins the pod to a host and turns a port clash into a CrashLoop. Follow postgres (30432) and clickhouse (30123). See `docs/development/kits.md`. The Presto and Trino coordinators still serve 8080 as a `hostPort`; their UI and JDBC endpoints declare `pod-selector`, so `<kit> sql`, `TARGET_*`, `<kit> status` and `status` use the node running the coordinator (`services/KitEndpointHost`).
- **Kits never set the pod network sysctls themselves.** `up`'s admission policy (`easydblab-pod-network-sysctls`) adds the tuned `net.*` values to every non-hostNetwork pod; a kit adds no `sysctls` block for those keys, and a value a kit pod does set is kept. See "Pod network tuning" in `docs/development/kits.md`.
- **Kits reach object storage only through the `STORE_*` variables** (`configuration/KitStoreVariables`, filled by the provider's `KitStore`; `services/aws/S3KitStore` on AWS). No kit file may contain `aws s3` or `s3://`, with no exemption; `KitResourcesStoreNeutralityTest` enforces it. A check against the store ("this backup name is taken") is a `store-absent` step, which the CLI runs through `ObjectStoreFiles`. clickhouse is the reference. See "Object storage" in `docs/development/kits.md`.
- **Kit scripts that run pods source the shared kit shell library** (`configuration/edl-kit-lib.sh`, found through `EDL_KIT_LIB`) instead of writing their own app-node check, pod placement, Pending wait, log follow, exit-code wait or gauge push. It runs under bash 3.2; see "Shared shell library" in `docs/development/kits.md` for the functions and the rules. `sysbench` and `clickhouse-benchmark` are the reference adopters.
