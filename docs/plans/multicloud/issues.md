# Multi-cloud plan, sections 6 and 7: issue map and earlier-branch reference

Part of [`plan.md`](plan.md) (revision 3).

## 6. Issue map (the lead edits issues; short bodies)

- **New N1** "Profiles name one destination: new profile.yaml, silent migration from settings.yaml,
  AWS setup".  Body: section 4, AWS only; `settings.yaml` is left untouched.
- **New N2** "Extract the neutral `:target-api` module and the test fixtures".  Body: Phase 3a.
- **New N3** "Record the Target in state.json".  Body: section 2 and Phase 4.
- **New N4** "AWS EKS target: easy-db-lab provisions the EKS cluster in `up` and removes it in
  `down`".  Body: Phase 6.  An existing EKS cluster uses the `k8s` destination.
- **#1062 (provider-agnostic epic)** rewrite the phases and long-term direction to section 3 and
  [`phases.md`](phases.md).  D1-D18 stay; add "every target has a profile, no flag picks it", the module
  names, decision M4, D16 as answered (VM-image database on VM targets only; a later Cassandra
  operator arrives as a kit), and "Phase 1 is the setup-first deliverable; the picker waits for 5a-ii".
- **#1058 (:provider-aws module)** rewrite: Phase 3b, the SDK leaves root, root keeps `implementation`;
  the gate is `test integrationTest testScripts` across every module.  "Exposes only its Koin module"
  and `runtimeOnly` move to 5h, the last Phase 5 PR.  `:aws-common` is created in 5a-i.
- **#702 (GCP), #40 (Azure), #1052 (GCP credentials)** keep, edited: module names, `GcpDestination`
  and `GcpLocation`, hidden behind the gate until complete, depends on Phase 5.
- **#1047 (existing K8s cluster)** reopen and rewrite: the Kubernetes target of section 4, the profile
  holds kubeconfig, context, a namespace prefix and store (`up` creates one namespace per cluster); tested on Rancher Desktop; absorbs #1102 (K8s error
  handler) and #1082 (init --kubeconfig), which close as superseded.
- **#745 (package cycles), #1059 (retry split), #1049 (Constants move)** keep; Phase 2.
- **#1061 (neutral storage path), #1055 (neutral kit store variables)** keep, moved to Phase 2.
  #1055 keeps the owner's body and drops the 2026-11-11 `requires:` amendment (K8); D14 `provider:` stands.
- **#1056 (ClusterNetwork)** keep as an AWS-internal deepening; not a prerequisite.
- **#1089, #1090, #1091, #1092, #1096** keep, as Phase 5 PRs 5b (#1089), 5e (#1090-#1092) and 5f (#1096).
- **Close as superseded:** #1040 (by N1 and N3), #1082 (by #1047), #457 (by #1058 and N2).  The lead
  decides on #1032 (the earlier local-K8s epic); its "no profile" model conflicts with D10.

## 7. The earlier local-K8s branch (#1163): reference only, no cherry-picks

**Rejected anti-patterns, by name:**
- #1163's profile skip: `EnvironmentRequirements.needsProfile` (`services/EnvironmentRequirements.kt:47`,
  used at `CommandExecutor.kt:274-278`) and its rule "@RequireProfileSetup applies only where the
  target environment has an AWS account, so a local workspace never asks for a profile".  Here every
  target has a profile, and nothing skips `@RequireProfileSetup` by capability.
- Its test `ClusterContractTest.kt:95-103`, "a cluster with no AWS account never asks the profile for
  its region or datacenter".  It asserts the rejected rule.
- `ProfileRegion` (`configuration/ProfileRegion.kt`) and `ClusterState.region(ProfileRegion)`: an
  AWS-only fallback to the profile's region.  Here the region is in `AwsLocation` in `state.json`, and
  the legacy read never falls back to the profile.
- `init --local`, `--data-dir`, `init --kubeconfig`, `Environment`, `Environment.DEFAULT`,
  `DeclaresEnvironment`, and any local provisioner (the owner's answer: the `k8s` destination targets
  a local Rancher Desktop cluster; no K3s-in-Docker target).

**Ideas carried over, changed:**
- `ClusterContract` shrinks to `TargetPlugin.features: Set<TargetFeature>` (`NODE_SSH`, `VM_IMAGE_DB`),
  for capabilities that span targets only.  Whether `up` runs the K3s bring-up is whether the plugin
  binds `VmBringUp`; there is no `VM_NODES` flag.  A plugin's own commands show only on its target.  Tooling, service access and store are chosen by which adapters the plugin's module binds.
- `EnvironmentBranchingTest` becomes `TargetBranchingTest`; the one allowed branch is the plugin lookup.
- `@RequiresCapability` becomes `@RequiresTargetFeature(NODE_SSH)` for VM-only commands (`cassandra`
  over SSH, profiling, Tailscale), checked after the profile check.
- `LocalClusterTooling` becomes the second `ClusterTooling` adapter.  The Homebrew formula in the
  owner's tap gains `depends_on "kubectl"` and `"helm"` (a manual edit in that repo, delivered in 5b), and a preflight names a missing binary.
- Port-forward service access (#1090), kubeconfig-only clients (#1089), backends as Services (#1091),
  the collector split (#1092), the capability probe (#1096): Phase 5.  The probe result is recorded in
  `KubernetesInfrastructure` at `init`.
- Namespace parameter (#1239): from `KubernetesInfrastructure.namespace` (per cluster, built from the
  location's prefix); VM targets keep the fixed default.
- Kit storage class (#1162) and no host paths (#1176): inputs a plugin supplies (decision M4).
- Neutral storage path (#1113, #1061): `ClusterStoragePath` in `:target-api`, Phase 2.
- Direct network mode: on main (#1046); Kubernetes targets record `direct`.

