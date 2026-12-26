## Context

Temporal needs a persistence store and a visibility store.

Store support, from Temporal's docs:
- Persistence (docs.temporal.io/temporal-service/persistence): Cassandra 3.11, 4.0 and 5.0.4+; PostgreSQL 13–16 tested.
- Visibility (docs.temporal.io/self-hosted-guide/visibility): PostgreSQL 12+ from v1.20; OpenSearch 2+ from v1.30.1; Elasticsearch 7/8. Cassandra is not allowed: standard visibility on Cassandra was deprecated in v1.21 and removed in v1.24.

Chart `temporalio/temporal` 1.10.0 (appVersion 1.33.0), read from the `temporal-1.10.0` tag:
- It has no subchart dependencies.
- It configures stores under `server.config.persistence.datastores.{default,visibility}`, with one of the keys `sql`, `cassandra` or `elasticsearch`.
- It runs a schema Job (a helm hook) that honours `createDatabase` / `manageSchema`. `schema.backoffLimit` defaults to 100 and `schema.activeDeadlineSeconds` to null (`values.yaml:670-675`). The Job takes its node selector from `admintools.nodeSelector` (`templates/server-job.yaml:161`); `schema` has no `nodeSelector` key of its own.
- `server.nodeSelector` (`values.yaml:86`) applies to every server service; `admintools.nodeSelector` and `web.nodeSelector` cover the other two Deployments.
- Its admin-tools env maps `aws-request-signing` to AWS_CREDENTIALS/AWS_REGION, so schema setup against a signed domain works.
- The server's ES config has `aws-request-signing {enabled, region, credentialProvider: aws-sdk-default}`.
- Server pods declare container port `metrics` 9090 (`templates/server-deployment.yaml:124-125`).

## Goals / Non-Goals

Goals:
- Four backend combinations: postgres; cassandra + postgres; cassandra + opensearch; ferrosa (CQL) + postgres.
- Full observability.
- Per-instance store names.

Non-goals:
- A Temporal worker or bench kit. A future kit can target `temporal` through its `native` endpoint and `temporal` capability.
- MySQL persistence.
- TLS or auth on the frontend.

## Decisions

### D1. kit.yaml shape
- `type: app`, in the `default` namespace.
- `install`: a typed `helm-repo` step, `temporal` → `https://go.temporal.io/helm-charts`.
- `start`:
  1. A shell step that runs `lib/render-values.sh`, which writes `values.generated.yaml`. It is in `lib/`, not `bin/`, because every `bin/*.sh` becomes a kit command.
  2. A typed `manifest` step, `template: temporal-nodeport.yaml`, `interpolate: true` (D4).
  3. A typed `helm` step: chart `temporal/temporal`, version `1.10.0`, release `${KIT_NAME}`, `values-file: values.generated.yaml`, `wait: true`, `timeout: 15m` (the plumbing change's D10). The 15m covers the schema hook against a large Cassandra cluster.
  4. A `wait` step for the frontend Deployment, condition Available.
- `stop`: `helm-uninstall` `${KIT_NAME}`, then a `delete` of the two NodePort Services. A teardown phase omits the kit-ref vars.
- Endpoints:
  - `Frontend gRPC` (`native`, node type app, 30733).
  - `Web UI` (`http`, app, 30808, path `/`).
- Capability `type: temporal`. It registers no command (plumbing D9).
- Args:
  - `--target` (kit-ref, required, prefix TARGET, endpoints postgresql+cql, match any).
  - `--visibility` (kit-ref, optional, prefix VISIBILITY, endpoints postgresql+opensearch, match any).
  - `--history-shards` (int, default 512). It is fixed for the life of the store.
  - `--persistence` (string, `auto|cql|sql`, default auto). It picks the protocol for a target that serves both, such as ferrosa.

### D2. Values rendering in a script, not in helm `values:`
Which fragment applies depends on which kit-ref vars resolved at start: a CQL target needs a `cassandra:` block and a PostgreSQL target a `sql:` block. kit.yaml has no conditional, so neither a `values-file` nor `values:` can choose between them. `lib/render-values.sh` chooses:
- `values/sql.yaml` (for either store), `values/cassandra.yaml` and `values/opensearch.yaml`, plus `values/base.yaml`, which holds the metrics, node selectors, schema Job limits and the ClusterIP services. The chart pins the images. `base.yaml` holds a `__DEFAULT_STORE__` and a `__VISIBILITY_STORE__` marker line; the script replaces each with its fragment, indented as the marker, and fills that store's tokens. A fragment line that ends in `#@if:<FLAG>` is kept only when the script sets that flag (the datacenter, host lookup and signing lines).
- The script fills `__PLACEHOLDER__` tokens with bash parameter expansion that splits on the token (`${line%%"$t"*}` and `${line#*"$t"}`), which treats the value as literal text. sed would break on `/`, `&` or `|` in a value, and the replacement of `${line//t/v}` reads `&` as the match in bash 5.2.
- It uses only the kit shell lib. It runs locally from the kit dir (as trino and presto do) and needs no cluster access.

Mode rules, each a failure before helm runs unless stated:
- `--persistence` other than `auto`, `cql` or `sql` fails, naming the allowed values.
- `cql` with no TARGET_CQL_HOSTS fails: "--persistence cql needs a target with a cql endpoint". `sql` with no TARGET_PG_HOST fails the same way for postgresql.
- `auto` is `cql` when TARGET_CQL_HOSTS is set, else `sql` when TARGET_PG_HOST is set, else the script fails ("--target <t> serves neither cql nor postgresql").
- Visibility, first match: VISIBILITY_OPENSEARCH_URL → `opensearch`; VISIBILITY_PG_HOST → `sql` on VISIBILITY_PG_*; TARGET_PG_HOST in sql persistence mode → `sql` on TARGET_PG_*. A visibility kit that serves both opensearch and postgresql therefore uses OpenSearch.
- CQL persistence with no visibility vars fails: `--visibility is required when --target is a CQL store (Temporal removed Cassandra visibility in Server v1.24)`.
- A chosen PostgreSQL store with an empty `<P>_PG_USER` fails, naming the kit and that it declares no `sql` capability. Ferrosa serves `postgresql` with no `sql` capability, so `--visibility ferrosa` hits this.

### D3. Store specifics
- Names: `NAME` is `KIT_NAME` with `-` replaced by `_`, computed with `tr`. `kit install` already makes the instance name lower-case. The database or keyspace is `${NAME}`, the visibility database is `${NAME}_visibility`, and the index is `${NAME}_visibility`. OpenSearch refuses uppercase index names; the install rule keeps them out.
- SQL: `pluginName: postgres12`, `driverName: postgres12`, `connectAddr: <P>_PG_HOST:<P>_PG_PORT`, user `<P>_PG_USER`, password `postgres` (the postgres kit uses `pg_hba` trust for 10.0.0.0/8), `createDatabase: true`, `manageSchema: true`.
- Cassandra:
  - `hosts` and `port: TARGET_CQL_PORT`. For the built-in Cassandra, `hosts` is all of TARGET_CQL_HOSTS. For a kit target (host lookup off, below), `hosts` is the first three of TARGET_CQL_HOSTS (already sorted): with lookup off gocql opens a pool to every listed host, and every address is a db node fronting the same NodePort Service, so 100 db nodes would mean 100 dials per pod start and 100 pools per session, through kube-proxy, for no extra reach. Three keeps a contact point when one node is down. TARGET_CQL_HOSTS keeps the full list.
  - `keyspace: ${NAME}` and `datacenter: TARGET_CQL_DATACENTER`; the datacenter line is omitted when unset.
  - `replicationFactor` = min(3, number of hosts in TARGET_CQL_HOSTS), the full count, not the trimmed `hosts`.
  - `consistency.default: {consistency: local_quorum, serialConsistency: local_serial}`.
  - `disableInitialHostLookup: true` when the target is a kit (TARGET is not `cassandra`). A kit's CQL endpoint is a NodePort; peer discovery would hand gocql pod addresses on 9042 that the NodePort does not front. The built-in Cassandra keeps host lookup, because its db nodes are reachable on 9042.
  - `createDatabase: true`, `manageSchema: true`.
- OpenSearch:
  - `version: v7`. OpenSearch 2 speaks the v7 API, and the client factory accepts v7, v8 or empty.
  - `url: {scheme: <s>, host: <h>:<p>}`, parsed from VISIBILITY_OPENSEARCH_URL. A URL without a port uses 443 for https and 80 for http. The AWS domain gives `https`/443; a kit endpoint gives `http` and its NodePort.
  - `indices.visibility: ${NAME}_visibility`.
  - When SIGNING=`aws-sigv4`: `aws-request-signing: {enabled: true, region: VISIBILITY_OPENSEARCH_REGION, credentialProvider: aws-sdk-default}`. Pods use node-identity credentials through IMDS, as clickhouse's node-identity store already does.
  - The domain's access policy is `Principal *`. The default domain version is 2.11, which meets the OpenSearch 2+ requirement.
- `base.yaml`:
  - `server.nodeSelector`, `admintools.nodeSelector` and `web.nodeSelector` are `{type: app}`, as trino's values do. The admintools selector also places the schema Job.
  - `schema.backoffLimit: 100` (the chart default) and `schema.activeDeadlineSeconds: 840`, below the 15m helm timeout. The deadline is the bound: a failed schema Job stops before helm gives up, so the next `start` does not race a Job still retrying. The Job restarts its containers (`restartPolicy: OnFailure`) and each restart counts toward `backoffLimit`, so a low limit would fail `start` in about a minute against a store that is still starting.
  - For a kit CQL target, `admintools.additionalEnv` sets `CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP=true` (marked `#@if:DISABLE_HOST_LOOKUP` in base.yaml). The chart passes it to every schema init container, so `temporal-cassandra-tool` dials only the listed NodePort hosts, as the server does. The SQL and OpenSearch tools ignore it.
  - In CQL mode, `render-values.sh` refuses an instance whose keyspace name would exceed 48 characters, the Cassandra limit.
  - `server.config.persistence.numHistoryShards: __HISTORY_SHARDS__` (the chart's key).

### D4. NodePorts
- The chart's services stay ClusterIP, because the chart's frontend httpPort would get a random nodePort.
- `temporal-nodeport.yaml` (interpolated) defines two Services, because a Service has one selector:
  - `${KIT_NAME}-frontend-np`: 7233→30733, selecting `app.kubernetes.io/instance=${KIT_NAME}, app.kubernetes.io/component=frontend`.
  - `${KIT_NAME}-web-np`: 8080→30808, selecting component `web`.
- Both ports are free in the current allocation. `BuiltinKitNodePortTest` enforces uniqueness.
- The first `start` step runs `edl_require_app_node` from the shared kit library, so a cluster with no app node fails at once rather than at the 15m timeout.
- The ports are fixed, so one Temporal instance runs at a time. `collision-check: true` refuses a second start of the same instance. `lib/preflight.sh`, the first start step, refuses a different instance: it fails when another Service holds a nodePort that `temporal-nodeport.yaml` sets, naming the port, the Service and its `easydblab/kit` instance. `kit install` (`requireInstallableKitName`) already makes the instance name a DNS label of at most 53 characters. The preflight also refuses a name over 51 characters, because `<name>-frontend-np` must fit in a Service name's 63 (and `<name>_visibility` in Postgres's 63), so the failure comes before anything is written. If kubectl cannot list the Services, it fails with a message that names the check, not with a bare `set -e` exit. It is POSIX sh, so the K3s image runs the same file.

### D5. Observability (hard requirement)
- `metrics:` holds one `type: scrape` job, `temporal`: port 9090, path `/metrics`, pod-selector `app.kubernetes.io/instance=${KIT_NAME},app.kubernetes.io/component=frontend|history|matching|worker`. `OtelManifestBuilder.buildPodScrapeJob` turns each pair into a `keep` relabel whose regex is the value, so the `|` alternation works.
- `base.yaml` sets `server.config.metrics.prometheus.listenAddress: 0.0.0.0:9090` and `timerType: histogram`. The metrics land in Mimir.
- Cardinality: the default histogram buckets are kept. The live run records the series count per service in METRICS.md; a count that needs trimming becomes a follow-up issue.
- `dashboards/temporal.json`:
  - uid `temporal-kit`, with a cluster variable, datasource pickers, and tags per docs/development/kits.md.
  - Built with the dashboard-editor agent.
  - Panels: service requests and errors by operation; persistence latency p50/p99 and errors; workflow start/complete rate; task-queue schedule-to-start latency; history shard ownership; goroutines and Go memory per pod (Temporal 1.33 exports no process CPU or resident-memory metric, and the collector scrapes no per-pod CPU).
  - Metric names are taken from the live catalog, not guessed.
- METRICS.md and metrics-catalog.json are produced with `bin/export-workload-metrics` against a running instance.

### D6. Readiness gate
Run inside the admin-tools pod (`kubectl exec deploy/${KIT_NAME}-admintools`): `temporal operator namespace create -n easydblab-smoke --address ${KIT_NAME}-frontend:7233`, then `temporal operator namespace describe -n easydblab-smoke`. The gate passes when describe returns the namespace. This round trip exercises persistence. Visibility is exercised by `temporal workflow list -n easydblab-smoke`, which returns cleanly.

## Alternatives considered

- Helm `values:` per mode: rejected, because kit.yaml cannot pick a block based on which kit-ref vars resolved.
- One generated fragment per combination, checked in: rejected. That is four or more near-duplicate files to keep in sync.
- Exposing the chart's frontend Service as NodePort: rejected, because httpPort gets a random port.
- Using Cassandra for visibility: impossible on server 1.24+.
- Bundling Elasticsearch: rejected by the owner (decision 1), and chart 1.x does not bundle it anyway.
- Enforcing "visibility required for CQL" at install: needs a declarative cross-arg rule; deferred.
- Refusing a re-install that changes `--visibility`: rejected. The old visibility store is kept, not deleted, and pointing an instance at a new store is a lab action. The README states that visibility history does not move.

## Risks / Trade-offs

- Ferrosa may not support the LWT that Temporal's Cassandra store needs. This is tested on a real cluster, and the result is recorded in the kit README.
- The postgres kit default (17) is newer than the versions Temporal tests (13–16). Record the outcome; do not change the postgres default.
- Applying the OpenSearch cluster settings may fail on the AWS managed domain. The fallback is `--skip-cluster-settings` through the schema job override.
- The visibility rule fails at `start`, not at `install`.
- The fixed NodePorts allow one instance per cluster at a time.
- `numHistoryShards` cannot change after the first start against a store.

## Test plan

Each test names its control: the change that must make it fail, seen to fail first and then reverted.

### Unit tier (`./gradlew test`, CI)
- `TemporalKitTest.parsesKitYaml` checks the args, prefixes, endpoint-match, endpoints and capability. Control: remove `prefix: VISIBILITY`.
- `TemporalKitTest.helmStepPinsChartAndTimeout`: the parsed start phase's `InstallStep.Helm` has chart `temporal/temporal`, version `1.10.0`, `wait = true` and `timeout = 15m`. Control: change the version in kit.yaml; then drop `wait`. (`HelmChartVersionPinTest` reads `bin/update-catalogs.sh.template` and does not apply to a typed helm step.)
- `TemporalKitTest.nodePortManifestIsAManifestStep`: the start phase holds a `manifest` step with `interpolate = true` for `temporal-nodeport.yaml`. Control: set `interpolate: false`.
- `BuiltinKitNodePortTest`, existing and data-driven: 30733/30808 are unique and in range. Control: set the web nodePort in `temporal-nodeport.yaml` to 30733, a duplicate.
- `TemporalKitScrapeTest.temporalPodScrapeKeepsInstanceAndComponents`: built from the real temporal kit.yaml metrics block, the job has `keep` relabels on `__meta_kubernetes_pod_label_app_kubernetes_io_instance` = the kit name and `..._component` = `frontend|history|matching|worker`, and addresses port 9090. Control: drop the component pair from kit.yaml. (`NodePortKitScrapeTest` compares a scrape with a NodePort Service's selector and port; 9090 is on no Service, so it cannot cover this.)
- Dashboard rules tests (the existing kit dashboard suite): the cluster variable and datasource pickers. `TemporalKitTest.dashboardInstallsUnderTheKitUid`: uid `temporal-kit` and the tags (no shared test checks the kit uid). Control: change the uid.
- `TemporalKitTest.endpointsMatchTheNodePortServices`: each endpoint port is the nodePort of a Service that selects the instance and component on the container port. Control: change the Web UI endpoint port in kit.yaml.
- `TemporalKitTest.metricsMdMatchesCatalog`: every catalog metric is documented. Control: delete one row from METRICS.md.

### Shell tier (`src/test/shell/temporal-render-values.test.sh`, CI)
Registered as `testTemporalRenderValues` with `tasks.register<Exec>` and `run-with-bashes.sh`, like `testSysbenchStartScript`, and added to `testScripts`. Bash 3.2 coverage gap, stated: `run-with-bashes.sh` adds a `/bin/bash` 3.x run only on macOS, and CI (`pr-checks`, ubuntu-latest) and the EC2 test servers have bash 5 only, so no automated run uses bash 3.2. The script therefore avoids bash 4 syntax by construction (the `tr` form above, no `declare -A`, no `mapfile`), and a second task runs the same test file inside the `bash:3.2` Docker image: `testTemporalRenderValuesBash32`, registered with `dockerExec` (the `DockerTestService` lock) like `testCompactorGateBusybox`, never `tasks.register<Exec>`, and kept out of the Docker-free `testScripts`. The implementer runs it once on an EC2 test server (tests never run on the laptop) and records the output in the PR. The single `dockerExec` run stays until #1396 (Run kit shell tests under bash 3.2 in CI) lands. It is Docker-free and needs no `yq`: it asserts on the rendered text with `grep` / `awk`. Every failure case also asserts that no output file is written.
- `pg_target_defaults_visibility_to_target`: `sql` under default and visibility, the same host, databases `temporal_postgres` / `temporal_postgres_visibility`. Control: drop the fallback branch.
- `cql_target_with_pg_visibility`: cassandra under default, with hosts, datacenter and keyspace; sql under visibility on VISIBILITY_PG_*. Control: read TARGET_PG_* for visibility.
- `rf_is_min_of_three_and_hosts`: RF 1 for one host, 3 for five hosts. Control: hardcode RF 3; then drop the cap.
- `kit_cql_target_lists_first_three_of_100_hosts`: a kit target with 100 sorted TARGET_CQL_HOSTS renders exactly the first three under `hosts`, RF 3 and host lookup off. Control: write all of TARGET_CQL_HOSTS.
- `kit_cql_target_trims_at_two_and_three_hosts`: exactly the two or three hosts, with no trailing comma. Control: drop the empty-list guard from the trim loop.
- `kit_cql_target_schema_job_skips_host_lookup`: the admintools env for a kit CQL target, none for the built-in Cassandra. Control: drop the env lines.
- `cql_keyspace_name_limit`: a 48-character name renders, 49 fails in CQL mode, 49 renders for SQL. Control: remove the check; then apply it in every mode.
- `builtin_cassandra_lists_every_host`: TARGET=`cassandra` with five hosts renders all five and no `disableInitialHostLookup: true`. Control: trim for every target.
- `cql_datacenter_omitted_when_unset`. Control: always print the line.
- `kit_cql_target_disables_host_lookup` and `builtin_cassandra_keeps_host_lookup` (TARGET=`cassandra`). Control: always set it.
- `cql_target_with_opensearch_visibility_signed`: elasticsearch with `aws-request-signing.enabled: true` and the region. Control: ignore SIGNING.
- `opensearch_unsigned_omits_signing_block`. Control: always emit the block.
- `opensearch_url_parsed`: `https://vpc-x.example:443` gives scheme https and host `vpc-x.example:443`; `http://10.0.1.5:30920` gives http and `10.0.1.5:30920`. Control: hardcode https/443.
- `opensearch_wins_over_pg_visibility`: both VISIBILITY_OPENSEARCH_URL and VISIBILITY_PG_HOST set. Control: check PG first.
- `pg_target_with_opensearch_visibility`: sql default, elasticsearch visibility. Control: let the TARGET_PG fallback run first.
- `cql_target_without_visibility_fails`: the message names `--visibility`. Control: remove the guard.
- `auto_prefers_cql_on_dual_target` and `persistence_sql_override_on_dual_target`. Control: ignore the arg; then prefer sql in auto.
- `persistence_cql_on_pg_only_target_fails` and `persistence_sql_on_cql_only_target_fails`. Control: fall through to the other mode.
- `persistence_invalid_value_fails`. Control: treat unknown as auto.
- `empty_pg_user_fails_naming_sql_capability` (ferrosa-like VISIBILITY vars). Control: remove the check.
- `no_target_vars_fails`. Control: remove the check.
- `history_shards_rendered`: `--history-shards 1024` gives `numHistoryShards: 1024`. Control: hardcode 512.
- `name_underscored`: KIT_NAME `temporal-pg` gives `temporal_pg_visibility`. Control: drop the `tr`.
- `value_with_slash_ampersand_pipe_is_literal`: a host value `a/b&c|d` appears unchanged. Control: substitute with sed `s/.../.../`.
- `history_shards_invalid_fails`: `abc`, `5x`, empty, `0` and `0512` each fail naming the value. Control: accept `0*`; then default an empty value.
- `opensearch_url_without_scheme_fails` and `opensearch_url_bad_scheme_fails` (`ftp://`). Control: remove each guard.
- `opensearch_http_url_defaults_to_port_80`. Control: default every scheme to 443.
- `opensearch_unknown_signing_fails` (`basic`). Control: treat an unknown value as unsigned.
- `empty_target_pg_user_fails`: `--persistence sql` on a ferrosa-like target, and a PG-only target with no `--visibility`. Control: remove the `--target` check.

### Integration tier (`./gradlew integrationTest`, CI)
- `TemporalKitIntegrationTest`, a Testcontainers helm image pinned by tag:
  - It runs `helm repo add` and `helm template temporal/temporal --version 1.10.0 -f <rendered>` for each of the four modes. `helm template` parses the rendered file, so a malformed fragment fails here. Control: break the indentation in one fragment.
  - It asserts the server ConfigMap's `persistence.datastores` driver keys, the schema Job commands (`temporal-sql-tool create-database`, `temporal-cassandra-tool create -k ...`, `temporal-elasticsearch-tool` with AWS env), and the metrics listenAddress. Control: set `manageSchema: false` in the sql fragment (the chart defaults an absent key to true).
  - It asserts every Deployment and the schema Job carry `nodeSelector: {type: app}`, and the Job has `backoffLimit: 100` and `activeDeadlineSeconds: 840`. Control: remove `admintools.nodeSelector`; the Job assertion fails. Then remove `schema.backoffLimit`.
  - `the schema Job skips peer discovery for a kit CQL target only`: `CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP=true` on `create-default-store` and `manage-schema-default-store` for a ferrosa-like target, absent for the built-in Cassandra. Control: drop the `#@if:DISABLE_HOST_LOOKUP` marker from the env lines; then drop the lines.
  - It runs a K3s server-side dry run (the FerrosaKitIntegrationTest pattern, SharedK3s) of the interpolated NodePort manifest. Control: give both Services the same name.
- `TemporalPreflightIntegrationTest` runs `lib/preflight.sh` in the SharedK3s container with its kubectl:
  - A free cluster and the instance's own Services pass. Control: drop the own-label skip.
  - Another instance's Services on 30733, and a Service of no kit on 30808, fail naming the port, the Service and the instance. Control: read the ports from a constant 30733 only; the 30808 case passes.
  - A 52-character name, which `requireInstallableKitName` accepts, is refused by the preflight, and a 51-character name passes. Control: remove the length check.

### Real cluster (run-test / easy-db-lab-tester, not CI; results recorded in the PR)
1. `postgres` target, no visibility.
2. `--target cassandra --visibility postgres`.
3. `--target cassandra --visibility opensearch` (cluster created with `--opensearch`).
4. `--target ferrosa --visibility postgres`. LWT failure is expected as a risk; record the outcome, and whether gocql connects with host lookup off.

Each run checks:
- the D6 gate passes;
- every temporal pod, and the schema Job pod, ran on an app node;
- `temporal_*` series appear in Mimir under the cluster label, and the series count is recorded;
- the dashboard panels show data;
- `stop`, then `kit info`, shows the release gone while the target kit or Cassandra is still running and the schema is still there;
- a second `start` reuses the schema.

Controls for the real cluster:
- Run (3) without `--visibility`. Start must fail before helm with the D2 message.
- In (2), run `cassandra stop`, then `temporal start`. It must fail with `Event.Kit.TargetNotServed` naming `cassandra start`. Then `cassandra restart` and `temporal start`, which must pass (the plumbing change's Restart fix).

CI runs the unit, shell and integration tiers. Only the four real-cluster runs need AWS.
