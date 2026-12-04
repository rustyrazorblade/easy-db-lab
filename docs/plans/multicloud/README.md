# Multi-cloud plan

This is the plan for #1062 (Support multiple cloud providers).  easy-db-lab moves from AWS only to a
set of destinations: AWS, an existing Kubernetes cluster, AWS EKS, GCP and Azure.  A profile names
one destination.  `init` records it in `state.json` as the `Target`.  Each deployment type is its own
Gradle module behind one neutral module, `:target-api`.

## Files

- [`plan.md`](plan.md): ground truth, the target model, the module layout and the profile design.
- [`phases.md`](phases.md): the phases and steps, with each step's scope, tests, controls and real run.
- [`leaks.md`](leaks.md): every root-to-AWS and AWS-to-root import, each with an owner step.
- [`test-moves.md`](test-moves.md): where each AWS SDK test file goes in the module split.
- [`issues.md`](issues.md): the issue map, and what was kept or rejected from the earlier local-K8s branch.
- [`owner-decisions.md`](owner-decisions.md): the owner's decisions behind the plan.

## Phase order

1. Profile destinations (`profile.yaml`, one destination per profile).
2. Prerequisites: pure moves and inversions (2a to 2r).
3. Module split: `:target-api` (3a), then `:target-aws` (3b).
4. `Target` in `state.json` (4a kotlinx, 4b the `Target`).
5. Existing Kubernetes cluster, the `k8s` destination (5a-i to 5h).
6. AWS EKS, provisioned by `up`.
7. GCP.
8. Azure.
9. Ungate each finished destination.

**Phases run strictly in order.**  The owner's rule: do not pull the Kubernetes phase (5) or any
later step forward.  Within a phase, steps run in the order listed in `phases.md`.

## Unit of work

Each step has an issue under #1062 (Phase 5 steps under #1047, GCP under #702, Azure is #40).  The
issue is the unit of work: it names the step, its scope, its tests and controls, its real run, and
the step it is blocked by.  #1062's body lists every step in order with its issue and status.
