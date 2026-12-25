## Why

The temporal kit (#703) needs two datastores: a persistence store and a visibility store. They come from three kinds of source. One is a kit (postgres or ferrosa). One is the built-in Cassandra on the db nodes. One is the cluster's OpenSearch domain. Today a kit can declare only one kit-ref arg. That arg must match every listed endpoint type. It always injects TARGET_* vars. And it can only name an installed kit. The `cql` endpoint type injects nothing, and there is no way to point a kit at Cassandra or OpenSearch, which the cluster provides itself.

## What Changes

- A kit may declare more than one `type: kit-ref` arg. Each arg may set `prefix` (default `TARGET`). The vars for that arg are `<prefix>_*`. Only the arg whose prefix is `TARGET` names the instance directory.
- A kit-ref arg may set `endpoint-match: any`, which accepts a target that has at least one of the listed endpoint types. The default `all` keeps today's behaviour.
- The `cql` endpoint injects `<P>_CQL_HOSTS` (every serving address, sorted, comma-separated), `<P>_CQL_PORT` and `<P>_CQL_DATACENTER`, using a new optional endpoint field `datacenter`. One builder, `EndpointVars`, names every `<P>_*` var.
- A new `opensearch` endpoint type injects `<P>_OPENSEARCH_URL`, `<P>_OPENSEARCH_SIGNING` and `<P>_OPENSEARCH_REGION`.
- Reserved kit-ref values: `cassandra` is the built-in Cassandra on the db nodes, and `opensearch` is the cluster's OpenSearch domain. `kit install` and kit-ref resolution refuse both names in any case, so no kit can be installed under them; `cleanup --kit cassandra` keeps working and empties the data and `logs` directories without deleting them, so the next `cassandra start` and the log collector can use them.
- A new provider-neutral port, `ClusterDatastores`, in target-api resolves reserved values. Its implementation, `AwsClusterDatastores`, is in target-aws. The built-in Cassandra rule (db private IPs, DC = region, available only while `cassandra` is in `runningKits`) is one target-api helper that `CqlSessionService` also uses. A reserved target that is not available fails with `Event.Kit.TargetNotServed`, which gains a `remedy` field.
- A root service, `KitRefVars`, turns every kit-ref arg into vars; `KitRunnerCommand` calls it.
- The typed `helm` step gains `wait` and `timeout`. `--timeout` reaches helm with or without `--wait`.
- `kit info` no longer errors on a capability type that registers no command. This brings the code in line with the existing kit-capabilities spec.

## Capabilities

### New Capabilities
- `cluster-datastores`: the provider-neutral port that resolves reserved kit-ref values to connection details.

### Modified Capabilities
- `kit-cross-targeting`: multiple kit-ref args, prefixes, endpoint-match, reserved values, and CQL/OpenSearch vars.
- `wire-protocol-endpoints`: the `cql` datacenter field and the `opensearch` endpoint type.
- `kit-install-command`: kit-name validation refuses the reserved names.
- `typed-install-steps`: the `helm` step's `wait` and `timeout` fields.

## Impact

- Root: `services/KitConfig.kt`, `services/KitEndpointResolver.kt`, new `services/EndpointVars.kt`, `services/KitRef.kt` and `services/KitRefVars.kt`, `services/InstallStep.kt`, `services/WorkloadStepExecutor.kt`, `services/HelmService.kt`, `services/CqlSessionService.kt`, `commands/KitName.kt` (moved to `services/KitName.kt`), `commands/install/KitInstallCommand.kt`, `KitRunnerCommand.kt`, `KitRefTargetValidator.kt`, `commands/kit/KitInfo.kt`, and `commands/cassandra/Start.kt` / `Stop.kt` / `Restart.kt` (the running-workload name; `Restart` today never records it, a bug fixed here).
- target-api: new `configuration/ClusterDatastores.kt` and `configuration/BuiltInCassandra.kt`; `Event.Kit.TargetNotServed` gains `remedy`.
- target-aws: a new `configuration/aws/AwsClusterDatastores.kt`, bound in `AwsServicesModule`.
- `kits/ferrosa/kit.yaml` gains `datacenter` on its cql endpoint.
- Docs: `docs/development/kits.md` (the bench kit targeting table).
- No change for existing kits: the default prefix is TARGET and the default endpoint-match is all.
