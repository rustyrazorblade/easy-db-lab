# Development Overview

Hello there. If you're reading this, you've probably decided to contribute to easy-db-lab or use the tools for your own work. Very cool.

## Prerequisites

Install these locally before building:

- **Java 21 or newer** (Temurin) via SDKMAN — Java 21 is the project default, but the
  build also works on newer JDKs (e.g. 25). The build compiles with whatever JDK you have
  installed and always emits Java 21 bytecode, so artifacts still run on older JVMs.
  One caveat: static analysis (`detekt`, and therefore the full `check` task) must run on
  **JDK 21** — detekt 1.23.8 cannot run under a JDK 25 runtime. Building, running, and
  testing the application all work on JDK 25; CI runs `check` on JDK 21.
- **Kotlin** and **Gradle** (the Gradle wrapper `./gradlew` is committed)
- **Docker** — for TestContainers-backed integration tests
- **mdbook** + **mdbook-admonish** — for previewing documentation

The example Spark jobs and their Cassandra Analytics build live in the separate
[`spark-examples`](https://github.com/rustyrazorblade/spark-examples) repository, so this
repo needs only a single JDK (21 or newer).

## Local Configuration (.env)

`bin/easy-db-lab` automatically loads a `.env` file from the project root if one exists. This is the recommended way to set per-developer configuration without modifying committed scripts.

### Setup

```bash
cp .env.example .env
# Edit .env with your values
```

`.env` is listed in `.gitignore` and will never be committed.

### Supported Variables

| Variable | Required | Default | Description |
|---|---|---|---|
| `AWS_PROFILE` | Yes (for e2e tests) | — | AWS credentials profile from `~/.aws/config` |
| `EASY_DB_LAB_INSTANCE_TYPE` | No | `c5d.2xlarge` | EC2 instance type for database nodes |
| `SIDECAR_IMAGE` | No | `ghcr.io/apache/cassandra-sidecar:latest` | Custom Cassandra sidecar container image |

Example `.env`:

```bash
AWS_PROFILE=sandbox-admin
# SIDECAR_IMAGE=102382809497.dkr.ecr.us-west-2.amazonaws.com/rustyrazorblade/cassandra-sidecar
# EASY_DB_LAB_INSTANCE_TYPE=c5d.4xlarge
```

Variables already exported in your shell always take precedence over `.env`.

## Building the Project

With the required tools installed:

```bash
./gradlew assemble
./gradlew test
```

## Documentation Preview

Preview documentation locally with live reload:

```bash
cd docs
mdbook serve
```

Then open http://localhost:3000 in your browser.

## Project Structure

The Gradle build has these parts:

- **Root module**: the CLI.
- **`target-api`**: the provider-neutral API every deployment target builds on: events, the cluster and profile models, the ports, and the neutral helpers.  It names no cloud provider, and `checkModuleContent` fails the build if it does.  Its test fixtures hold the shared test helpers.
- **`aws-common`**: the AWS library every AWS target builds on: credentials, the client factory, the STS identity, the AWS error handler and retry policies, the S3 object store, the AWS constants and the IAM policies.  It builds on `target-api` alone and holds no Koin module.  Its test fixtures hold the shared SDK boundary rules, and its integration-only fixture feature holds the shared LocalStack container.
- **`target-aws`**: the AWS deployment target: the EC2, AMI, VPC, IAM, EMR, OpenSearch and SSM adapters, the AWS Koin modules, and the AWS profile destination.  With `aws-common` and the lease agent's S3 adapter, it is one of the modules that depend on the AWS SDK, and it builds on `aws-common` alone, never on the root module.  Its test fixtures hold the AWS test helpers, and a second fixture feature that only the integration tiers depend on holds the AWS bindings on the shared LocalStack container.  Neither exposes an SDK type, and the SDK is not on the root module's test classpath, so a root test that names an SDK type does not compile.
- **`compactor-lease`**: the account compactor's lease agent, shipped as its own jar.
- **`build-logic/`**: an included build with the `easydblab.kotlin-module` convention plugin, which every module applies.  It sets the Java 21 target and warnings as errors.  It adds the unit tier (`src/test`), the integration tier (`src/integrationTest`, which needs Docker), ktlint, detekt with no baseline, and Kover with a per-module coverage floor.  `./gradlew check` runs all of these in every module.  Root's Kover report aggregates every module.
- **Documentation**: the manual you're reading now, in `docs/`.

## Architecture

The project follows a layered architecture:

```
Commands (PicoCLI) → Services → External Systems (K8s, AWS, Filesystem)
```

### Layer Responsibilities

- **Commands** (`commands/`): Lightweight PicoCLI execution units
- **Services** (`services/`, `providers/`): Business logic layer
- **Kernel** (`kernel/`): Types shared by commands, services and providers, such as the `PicoCommand` interface and the provider error contract. It keeps those layers from depending on each other.
- **Provider boundary**: AWS SDK types stay in `providers/aws` and `services/aws` (and `compactorlease/aws` in the lease agent module); the root module does not compile against the SDK, and a unit test in the AWS modules (`SdkBoundaryTest`) fails the build if one appears elsewhere.

For more details, see the project's `CLAUDE.md` file.
