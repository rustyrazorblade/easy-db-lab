# Kubernetes Package

This package provides Kubernetes client operations using the Fabric8 Kubernetes Client, with SOCKS5 proxy support for accessing private K3s clusters.

## Architecture

```
Command → SocksProxyService.ensureRunning(controlHost)
        → K8sService (services/) → K8sClientProvider.createClient()
        → WorkspaceKubeconfig.require(context.workingDirectory)
        → KubernetesClientFactory.createClient(kubeconfigPath)
        → client operations / ManifestApplier.applyManifest()
        ↕
  SSH tunnel (SOCKS5) → K3s API (10.0.x.x:6443)
```

## Files

| File | Purpose |
|------|---------|
| `WorkspaceKubeconfig.kt` | The one place that resolves the workspace kubeconfig path |
| `ManifestApplier.kt` | Server-side apply for typed K8s resources |
| `KubernetesClientFactory.kt` | Client creation with SOCKS5 proxy config |
| `KubernetesModule.kt` | Koin DI registration |
| `KubernetesTypes.kt` | Data classes (KubernetesJob, KubernetesPod, KubernetesNode) |

## Workspace binding

The K8s module is bound to the cluster workspace. `K8sService` (in `services/`) takes no host: every
operation opens a client through `K8sClientProvider.createClient()`, which reads the kubeconfig that
`WorkspaceKubeconfig` resolves against `Context.workingDirectory`. Nothing else builds the kubeconfig
path; call `WorkspaceKubeconfig.file`, `exists` or `require`. The read queries (`listJobs`, `listPods`,
`listPodsByLabel`, `getNodes`, `isReachable`) are `K8sReadOperations`, part of `K8sService`; they return
`Result<T>`, and a `null` namespace means all namespaces.

## SOCKS5 Proxy Pattern

K3s API servers run on private IPs, so all access goes through an SSH tunnel:

1. `SocksProxyService.ensureRunning(controlHost)` — starts SSH dynamic port forwarding
2. `ProxiedKubernetesClientFactory` configures Fabric8 client with `socks5://127.0.0.1:{port}`
3. All K8s API traffic tunnels through SSH to the private cluster

```kotlin
// In ProxiedKubernetesClientFactory — the port is read from Constants.Proxy.PORT_PROPERTY,
// NOT passed in and NOT set as the global socksProxyHost (which would capture the AWS SDK too).
config.httpsProxy = "socks5://127.0.0.1:$port"
config.connectionTimeout = 30000  // Increased for SOCKS proxy
config.requestTimeout = 60000
```

`createClient` names the kubeconfig path in every failure. An unreadable file throws an `IOException` with the cause kept (a missing file is still a cluster never reached, see `ClusterReach`). A file that does not parse throws an `IllegalStateException` with the path and the parser's exception class only: the parser's message quotes the start of the file, which holds client keys and tokens, so neither it nor the cause is kept. Print a failure with `Throwable.reason()`, which shows the cause behind the client's generic "An error has occurred." wrapper. `WorkspaceKubeconfig.require` throws `KubeconfigNotFoundException` (an `IllegalStateException`) when the workspace has no kubeconfig, so a caller can tell a workspace `up` has not reached yet from any other failed check.

## Managed clusters

A managed cluster's API (EKS) is public, so it is reached with no tunnel. `KubernetesClientFactory.createClient(config)` builds a client from an in-memory `Config` with the cluster timeouts and no proxy. `services/ServiceAccountKubeconfig` uses it during `up`, before any kubeconfig exists, with the provider's short-lived bootstrap token, which it asks for again on every request. It server-side applies the `easy-db-lab-admin` ServiceAccount in `kube-system` (`Constants.Kubernetes`), its `cluster-admin` binding and its token Secret. Then it writes the workspace kubeconfig (mode 0600, through `WorkspaceKubeconfig.fileForWrite`) with that long-lived token and waits for every node to be `Ready`. A second `up` reapplies the same objects, which changes nothing. Once the kubeconfig exists, every later client is built from it as above.

## ManifestApplier

Applies K8s manifests using Fabric8's typed server-side apply (not generic resources).

**Supported resource kinds:** Namespace, ConfigMap, Service, DaemonSet, Deployment, StatefulSet, Secret, Job

```kotlin
// Apply a YAML file
ManifestApplier.applyManifest(client, File("deployment.yaml"))

// Apply YAML string
ManifestApplier.applyYaml(client, yamlContent)
```

Handles multi-document YAML (separated by `---`). Each document is parsed for its `kind` and routed to the appropriate typed Fabric8 loader.

## Koin Registration

```kotlin
val kubernetesModule = module {
    factory<KubernetesClientFactory> {
        // No proxy args — the factory reads the SOCKS port from Constants.Proxy.PORT_PROPERTY at
        // client-creation time (per-client, explicit; the global socksProxyHost is never set).
        ProxiedKubernetesClientFactory()
    }
}
```

The factory is registered with **factory** scope. `K8sClientProvider` (a singleton) creates a new client per operation and the caller closes it.

## K8s Resource Location

All K8s resources are built programmatically using Fabric8 manifest builders in
`src/main/kotlin/com/rustyrazorblade/easydblab/configuration/` subpackages.
XML/YAML config files are stored as classpath resources under the corresponding
`src/main/resources/com/rustyrazorblade/easydblab/configuration/` paths.
