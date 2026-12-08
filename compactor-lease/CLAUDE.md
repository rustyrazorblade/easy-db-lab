# compactor-lease Module

This module is the account compactor's lease agent.  It runs in the `lease` container of the `account-compactor` pod, on every cluster's control node.  It makes sure that only one pod per object store runs its compactors.  The user guide is `docs/user-guide/compactor.md`; the pod itself is built in the root module's `configuration/compactor/` (see `configuration/CLAUDE.md`).

## Why it is a separate module

The module has no dependency on the root module.  It ships as a shadow jar, `agents/compactor-lease.jar` in the distribution and `/agents` in the Jib image.  A stock JRE image (`eclipse-temurin:21-jre`) runs it, so the pod works on dev and branch builds and on both CPU architectures.  `CompactorAgentInstaller` uploads the jar to `/mnt/db1/compactor/agent/<sha256>.jar` on the control node; a new jar has a new path, so it rolls the pod.

Keep the dependency direction one way: the root module may use this module, and this module never uses the root module.  The root module uses it in two places:

- `services.aws.S3CompactorLeaseSource` (in `target-aws`) reads the lease with `S3ConditionalObjects`, and `CompactorLeaseReader` (in the root `services` package, built on that source through the neutral `CompactorLeaseSource` port) parses the result with `LeaseRecord` for `observability compactor status`.
- Its integration tests run `ConditionalObjectsContract` against `S3ConditionalObjects` on LocalStack.

`ConditionalObjects` is the only conditional-write port.  The root module's `ObjectStore` has no conditional methods.

## Classes

- `ConditionalObjects` — the conditional-write port: `read`, `createIfAbsent` and `replaceIfVersionMatches`.  It is the only primitive the lease uses.  No operation is retried, because a retry of a write that landed reports a lost race.
- `aws/S3ConditionalObjects` — the port on S3, with `If-None-Match: *` and `If-Match: <ETag>`.  S3 412 and 409, and 404 `NoSuchKey` on a replace, are a lost race; everything else throws, a 404 `NoSuchBucket` included.  The SDK's retries are off for both PUTs.
- `LeaseRecord` — the body of `leases/compactor.json`: holder, sequence, TTL and renewal time.  No lease decision reads the renewal time.
- `LeaseTiming` — the timing values.  It cannot be built when the worst-case stop is not less than the TTL.  The values come from `Constants.Compactor.Lease` in the root module, through environment variables.
- `LeaseClock` — one node's monotonic and wall clocks.  Every lease decision uses the monotonic clock only.
- `LeaseLoop` — the lease state machine.  It creates, renews, takes over and gives up the lease, and opens or closes the gate.  A renewal that does not succeed reads the lease back once and keeps the lease when the store holds its own write.  It catches `Exception` only: an `InterruptedException` closes the gate and propagates with the flag set, and `runUntilInterrupted` is the agent's loop.
- `Gate` and `GateFile` — what the agent tells the compactor containers.  `GateFile` writes `valid-until` (epoch seconds, by a write and a rename) and the `ready` marker for the readiness probe, in the emptyDir the pod shares.
- `ScratchWipe` — empties the compactors' scratch directories when the agent takes the lease.
- `LeaseAgentConfig` — the agent's configuration, read from the pod's environment.
- `aws/S3LeaseStore` — `withS3LeaseStore` builds the agent's S3 client (call timeouts within `LeaseTiming.storeCallTimeout`, the default credentials chain) and hands the block an `S3ConditionalObjects`.
- `LeaseAgentMain` — the jar's entry point.  It uses the node's instance role through IMDS (by `withS3LeaseStore`) and logs every lease transition to stdout.

The AWS SDK appears only in the `aws` subpackage.  The root module's `PackageBoundaryTest` scans this module too and names `compactorlease.aws..` as an adapter package; nothing else here may name an SDK type.

The gate script that reads `valid-until` is not in this module.  It is `compactor-gate.sh` in the root module's resources, and its tests are in `src/test/shell/`.

## Tests

- The module applies the `easydblab.kotlin-module` convention plugin (`build-logic/`): it has both test tiers, ktlint, detekt with no baseline, and a Kover floor (`moduleCoverage` in its `build.gradle.kts`) that `check` enforces.  It has no integration tests of its own yet; the LocalStack runs are in the root module.
- The unit tests run with `./gradlew :compactor-lease:test`.  `LeaseLoopTest` drives the state machine on a fake clock against `InMemoryConditionalObjects`.
- The test fixtures hold `InMemoryConditionalObjects` and `ConditionalObjectsContract`.  The contract runs against the in-memory adapter here and against `S3ConditionalObjects` on LocalStack in the root module's `src/integrationTest/` (`S3ConditionalObjectsIntegrationTest`).  Every adapter must pass the same contract.
- `CompactorPodIntegrationTest` in the root module's `src/integrationTest/` runs the real jar and the real gate in containers.
