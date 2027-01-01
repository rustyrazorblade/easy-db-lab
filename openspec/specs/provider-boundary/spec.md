# provider-boundary Specification

## Purpose
Keep cloud SDK types inside the provider adapter packages, and keep the package cycles around that boundary broken, so another cloud provider can be added without untangling SDK types from the rest of the code. The unit test tier enforces it.
## Requirements
### Requirement: Cloud SDK types stay inside the provider adapters

No main class outside the AWS adapter packages (`providers.aws..`, `services.aws..`, and the lease agent's `compactorlease.aws..`) SHALL depend on any AWS SDK type (`software.amazon.awssdk..`). This covers imports, signatures, class literals, type checks, and SDK types that appear only in a `catch` clause. The unit test tier SHALL enforce the rule with no allowlist. The rule SHALL scan main classes only.

#### Scenario: The rule passes on the current tree

- **WHEN** the unit test tier runs
- **THEN** the boundary test reports zero violations
- **AND** the test carries no allowlist of excepted classes

#### Scenario: A new SDK import outside the adapters fails the build

- **GIVEN** a main class outside the adapter packages that references an SDK type, for example `S3Client` in a command
- **WHEN** the unit test tier runs
- **THEN** the boundary test fails
- **AND** the failure message names that class and the SDK type

#### Scenario: An SDK exception caught outside the adapters fails the build

- **GIVEN** a main method outside the adapter packages whose only SDK reference is a `catch` of an SDK exception type
- **WHEN** the unit test tier runs
- **THEN** the boundary test fails and names the method, the SDK exception type and its location

#### Scenario: Test classes are not scanned

- **GIVEN** test classes that use SDK types
- **WHEN** the boundary test runs
- **THEN** none of them is reported
- **AND** the scanned set contains the application entry point, the lease agent's entry point and no test-support class, so the rule cannot pass by scanning nothing

### Requirement: AWS-boundary package cycles stay broken

No main class in `providers..` SHALL depend on a class in `services..`. No main class in `configuration..` SHALL depend on a class in `providers..`. The unit test tier SHALL enforce both rules.

#### Scenario: providers does not depend on services

- **WHEN** the unit test tier runs
- **THEN** the package test finds no dependency from `providers..` to `services..`

#### Scenario: configuration does not depend on providers

- **WHEN** the unit test tier runs
- **THEN** the package test finds no dependency from `configuration..` to `providers..`

#### Scenario: Dependency wiring still resolves after the split

- **WHEN** the application's dependency modules are loaded
- **THEN** every AWS client, AWS service, and registered provider error handler resolves
- **AND** the error reporter resolves with no user profile present

### Requirement: A target plugin binds its lifecycle ports through its own module

Each deployment type SHALL be its own Gradle module; the AWS EKS target is `:target-aws-eks`, which depends on `:aws-common` only, and root depends on it with `runtimeOnly`.  A `TargetPlugin` SHALL give its command bindings as `module(target)`, empty by default.  `CommandExecutor` SHALL load, after the workspace/profile check, only the module of the active profile's destination, once per Koin graph, with overrides off: a plugin binding that collides with a root binding SHALL fail the command with `Command.PluginModuleConflict`, which names the plugin and the type.  A command that needs no profile SHALL load no module.

The managed-cluster ports are neutral and live in `target-api` (`services/lifecycle/`): `ClusterProvisioning` (`initSettings`, `provision`), `ClusterTeardown` (`teardown`) and `StatusSections` (`sections`).  The AWS EKS module SHALL bind exactly these three and keep its clients and AWS services inside the module.  `init`, `up`, `down` and `status` SHALL take the managed path only when `ClusterProvisioning` is bound; a binding of `ClusterTeardown` or `StatusSections` alone SHALL NOT change their path.

#### Scenario: Only the active target's module loads

- **GIVEN** two target plugins on the classpath and a profile whose destination is one of them
- **WHEN** a command that needs the profile runs
- **THEN** only that plugin's module is loaded

#### Scenario: A plugin binding cannot replace a root binding

- **GIVEN** a target plugin whose module binds a type root already binds
- **WHEN** a command loads that plugin's module
- **THEN** the command fails with `Command.PluginModuleConflict` naming the plugin and the type, and the root binding is unchanged

#### Scenario: The teardown and status ports alone keep the VM path

- **GIVEN** a target plugin that binds `ClusterTeardown` and `StatusSections` but not `ClusterProvisioning`
- **WHEN** the user runs `down` or `status`
- **THEN** the command takes the VM path

