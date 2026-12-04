# Multi-cloud plan: owner decisions

Part of [`plan.md`](plan.md).  The owner's answers that shaped revision 3, kept as the record of why.
- Q2 (2026-11-22): the `k8s` destination must deploy into a local Rancher Desktop cluster.  No local provisioner and no K3s-in-Docker target.  Add a Rancher Desktop run to the Phase 5 tests.
- New rule (2026-11-22): every cluster uses the same container configuration (the same images and manifests for kits and the observability stack) so environments are consistent.  No per-target manifest forks; target differences sit only in the target module (storage class, object store, node access).  Show how the plan enforces it (one manifest source, a test that renders it for each target).

## Q1 answered (owner, 2026-11-22): EKS

"if you had an existing EKS cluster, you would use the general k8 deployment on it.  using the `eks` module would provision for you"

- `aws-eks` destination: easy-db-lab CREATES the EKS cluster (control plane and node group) in `up`, and `down` removes it.
- An existing EKS cluster (or any existing K8s cluster) uses the `k8s` destination with its kubeconfig. No EKS-specific path for existing clusters.

## Q2 answered (owner, 2026-11-22): what "same container configuration" covers

"some things (cassandra on the ami) can only work if there's an AMI that you can SSH into and use as a VM.  The other stuff is all containers, I think.  all the kits are, the observability stack."

- D16 stands: a VM-image database (Cassandra on the AMI) runs on the VM image over SSH, and only on VM targets (aws, gcp, azure).
- Kits and the observability stack are containers with ONE manifest source on every target (M4, ManifestParityTest).
- On k8s and aws-eks there is no VM image, so VM-image database commands are unavailable there (a target feature, not a flag); a database on those targets comes from a kit.

## Owner note (2026-11-22): Cassandra operator later

"I will be adding (later) a cassandra operator"

- Cassandra on k8s / aws-eks will come from a Cassandra operator the owner adds later. It is NOT in this plan's scope; do not build it.
- The plan must not block it: a database on a container target arrives the same way as any kit (one manifest source, the same on every target), and nothing in the target API assumes Cassandra means the VM image.

## Q3 answered (owner, 2026-11-22): profiles for non-AWS tests

The owner lifted the "no new profiles / never set EASY_DB_LAB_PROFILE" rule for this development: "that rule needs to be lifted for this development".
- Non-AWS real runs use one named profile per destination in the real ~/.easy-db-lab (e.g. `rancher` for k8s on Rancher Desktop), selected with EASY_DB_LAB_PROFILE=<name>.
- AWS runs keep using `default`. No throwaway or per-test profiles.
- EASY_DB_LAB_USER_DIR is NOT the mechanism for non-AWS tests (it may still isolate the Phase 1 migration test).

## Q4 answered (owner, 2026-11-22): CPU architecture

"I'm not worried about the Cassandra images yet, that doesn't work here yet, it's a separate feature"

- Cassandra container images (and arm64 Cassandra) are OUT OF SCOPE for this plan. They belong to the later Cassandra-operator feature.
- Lead decision on the rest: the observability stack and kits run NATIVELY on arm64 on Rancher Desktop. That means multi-arch images where upstream has them, and an arch-matched otelcol download (no emulation).
- up on a Kubernetes target checks node architecture and fails, naming each image that lacks it (unchanged).

## Owner follow-up (2026-11-22): arm64 and the Cassandra operator

"getting native mac images isn't a high priority, break it out into a separate follow up task."
"for cassandra, we'll probably build an operator to manage it as a follow up.  most likely in Rust"

- Native arm64 work leaves this plan and becomes a separate follow-up issue: the image catalog, bin/verify-image-arches, the up arch check, the arch-matched otelcol download and the S3 Manager digest pin.
- Lead decision: the Phase 5 Rancher Desktop run uses the amd64 images under Rancher Desktop's emulation. It is a functional test only, never performance data. No arch check in this plan, because a failing check would block that run.
- The Cassandra operator is a later, separate feature, most likely written in Rust. It is out of scope here; the plan must only not block it.
