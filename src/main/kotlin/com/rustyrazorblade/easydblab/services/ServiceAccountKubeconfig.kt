package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.writeTextAtomically
import com.rustyrazorblade.easydblab.kernel.causeChain
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.kubernetes.KubernetesClientFactory
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import io.fabric8.kubernetes.api.model.AuthInfo
import io.fabric8.kubernetes.api.model.Cluster
import io.fabric8.kubernetes.api.model.NamedAuthInfo
import io.fabric8.kubernetes.api.model.NamedCluster
import io.fabric8.kubernetes.api.model.NamedContext
import io.fabric8.kubernetes.api.model.Node
import io.fabric8.kubernetes.api.model.Secret
import io.fabric8.kubernetes.api.model.SecretBuilder
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBindingBuilder
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.OAuthTokenProvider
import io.fabric8.kubernetes.client.utils.Serialization
import io.netty.channel.ConnectTimeoutException
import io.netty.handler.ssl.SslHandshakeTimeoutException
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.Base64
import io.fabric8.kubernetes.api.model.Config as Kubeconfig
import io.fabric8.kubernetes.api.model.Context as KubeContext

/**
 * Writes the workspace kubeconfig of a managed cluster from the access its target returned, and
 * returns once the cluster's nodes are `Ready`. A port, so the managed commands' tests run with no
 * cluster; [ServiceAccountKubeconfig] is the one implementation.
 */
fun interface ManagedKubeconfig {
    /** Writes the kubeconfig for the cluster [access] reaches, waits for its nodes and returns what it saw. */
    fun mint(access: ClusterAccess): MintedKubeconfig
}

/**
 * The workspace kubeconfig `up` wrote, and how many nodes it saw `Ready` through it, so the event
 * that reports the cluster up carries the measured count, not the count the user asked for.
 *
 * @property file the absolute path of the workspace kubeconfig
 * @property readyNodes how many nodes the last look saw `Ready`, at least the count `up` waited for
 */
data class MintedKubeconfig(
    val file: File,
    val readyNodes: Int,
)

/**
 * Turns the short-lived admin access a managed target returns into the workspace kubeconfig every
 * later command uses, so no command after `up` needs the provider's credentials to reach the cluster.
 *
 * With the provider's token, it applies (server-side, so a second `up` changes nothing) the service
 * account `easy-db-lab-admin` in `kube-system`, its binding to `cluster-admin` and a long-lived token
 * Secret for it. It waits for the token, writes the kubeconfig (mode 0600), then waits with that
 * kubeconfig until the cluster's nodes are `Ready`, which also proves the kubeconfig works.
 *
 * It lives in `services` and not in `kubernetes`, because it takes [ClusterAccess] and `services`
 * already depends on `kubernetes`.
 *
 * @param workspace the workspace the kubeconfig is written to
 * @param clientFactory builds the bootstrap client and the client of the written kubeconfig
 * @param timing every wait; tests pass short ones
 */
class ServiceAccountKubeconfig(
    private val workspace: File,
    private val clientFactory: KubernetesClientFactory,
    private val timing: Timing = Timing(),
) : ManagedKubeconfig {
    /**
     * The waits of a bootstrap.
     *
     * @property bootstrap how long the API may stay unreachable (a new endpoint's DNS name, a refused connection)
     * @property token how long the token controller may take to fill the Secret
     * @property nodesReady how long the nodes may take to be `Ready`
     * @property interval the time between looks
     */
    data class Timing(
        val bootstrap: Duration = Constants.Kubernetes.BOOTSTRAP_TIMEOUT,
        val token: Duration = Constants.Kubernetes.TOKEN_TIMEOUT,
        val nodesReady: Duration = Constants.Kubernetes.NODES_READY_TIMEOUT,
        val interval: Duration = Constants.Kubernetes.POLL_INTERVAL,
    )

    /**
     * Writes the workspace kubeconfig for the cluster [access] reaches and waits until its nodes are
     * `Ready`.
     *
     * @return the kubeconfig written
     */
    override fun mint(access: ClusterAccess): MintedKubeconfig {
        val tokenData = clientFactory.createClient(bootstrapConfig(access)).use { client -> applyAdmin(client, access) }
        val kubeconfig = writeKubeconfig(access.endpoint, tokenData)
        return MintedKubeconfig(kubeconfig, awaitNodesReady(kubeconfig, access.nodeCount))
    }

    private fun bootstrapConfig(access: ClusterAccess): Config =
        Config.empty().apply {
            masterUrl = access.endpoint
            caCertData = access.caData
            // Asked for each request, so a token that expires during a long wait is replaced.
            oauthTokenProvider = OAuthTokenProvider { access.bootstrapToken() }
        }

    /** Applies the service account, its binding and its token Secret, and returns the Secret's data once it holds the token. */
    private fun applyAdmin(
        client: KubernetesClient,
        access: ClusterAccess,
    ): Map<String, String> {
        awaitApi(client, access)
        client
            .rbac()
            .clusterRoleBindings()
            .resource(adminBinding())
            .fieldManager(Constants.Kubernetes.FIELD_MANAGER)
            .forceConflicts()
            .serverSideApply()
        client
            .secrets()
            .inNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
            .resource(tokenSecret())
            .fieldManager(Constants.Kubernetes.FIELD_MANAGER)
            .forceConflicts()
            .serverSideApply()
        return pollUntilOrThrow(
            what = "the token of service account ${Constants.Kubernetes.ADMIN_SERVICE_ACCOUNT}",
            timeout = timing.token,
            interval = timing.interval,
            isTransient = ::isUnreachable,
            done = ::holdsToken,
        ) {
            client
                .secrets()
                .inNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
                .withName(Constants.Kubernetes.ADMIN_TOKEN_SECRET)
                .get()
                ?.data
                .orEmpty()
        }
    }

    /**
     * Applies the service account once the API answers. A connection that times out is retried
     * like an unreachable one while the endpoint may still be coming up; one that still times out
     * when [Timing.bootstrap] ends fails naming the endpoint. If the endpoint was narrowed, this
     * machine's address is most likely not one it accepts, so the failure also names them and the remedy.
     */
    private fun awaitApi(
        client: KubernetesClient,
        access: ClusterAccess,
    ) {
        runCatching {
            pollUntilOrThrow(
                what = "the cluster API at ${access.endpoint}",
                timeout = timing.bootstrap,
                interval = timing.interval,
                isTransient = { isUnreachable(it) || isTimedOut(it) },
                done = { true },
            ) { applyServiceAccount(client) }
        }.onFailure { failure ->
            if (isTimedOut(failure)) throw IllegalStateException(endpointTimedOut(access, failure), failure)
        }.getOrThrow()
    }

    /** The timeout failure; it names the accepted addresses and the remedy only for an endpoint narrowed to some. */
    private fun endpointTimedOut(
        access: ClusterAccess,
        failure: Throwable,
    ): String {
        val timedOut =
            "The connection to the cluster API at ${access.endpoint} still timed out after ${timing.bootstrap.toSeconds()}s " +
                "(${failure.causeChain().last()})."
        return when {
            Constants.Network.EVERY_ADDRESS_CIDR in access.allowedCidrs -> timedOut
            else ->
                "$timedOut Its endpoint accepts only ${access.allowedCidrs.joinToString(", ")}, and this machine's address " +
                    "as the endpoint sees it may not be one of them (a VPN or a proxy can change it). Run 'init --clean' " +
                    "without '--no-open' to open the endpoint to every address, or run 'up' from the machine whose address it accepts."
        }
    }

    private fun applyServiceAccount(client: KubernetesClient) {
        client
            .serviceAccounts()
            .inNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
            .resource(
                ServiceAccountBuilder()
                    .withNewMetadata()
                    .withName(Constants.Kubernetes.ADMIN_SERVICE_ACCOUNT)
                    .withNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
                    .endMetadata()
                    .build(),
            ).fieldManager(Constants.Kubernetes.FIELD_MANAGER)
            .forceConflicts()
            .serverSideApply()
    }

    private fun adminBinding() =
        ClusterRoleBindingBuilder()
            .withNewMetadata()
            .withName(Constants.Kubernetes.ADMIN_SERVICE_ACCOUNT)
            .endMetadata()
            .withNewRoleRef()
            .withApiGroup("rbac.authorization.k8s.io")
            .withKind("ClusterRole")
            .withName(Constants.Kubernetes.ADMIN_CLUSTER_ROLE)
            .endRoleRef()
            .addNewSubject()
            .withKind("ServiceAccount")
            .withName(Constants.Kubernetes.ADMIN_SERVICE_ACCOUNT)
            .withNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
            .endSubject()
            .build()

    private fun tokenSecret(): Secret =
        SecretBuilder()
            .withNewMetadata()
            .withName(Constants.Kubernetes.ADMIN_TOKEN_SECRET)
            .withNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
            .addToAnnotations(Constants.Kubernetes.SERVICE_ACCOUNT_NAME_ANNOTATION, Constants.Kubernetes.ADMIN_SERVICE_ACCOUNT)
            .endMetadata()
            .withType(Constants.Kubernetes.SERVICE_ACCOUNT_TOKEN_TYPE)
            .build()

    /** Writes the kubeconfig that authenticates as the service account, readable by its owner only. */
    private fun writeKubeconfig(
        endpoint: String,
        tokenData: Map<String, String>,
    ): File {
        val token = String(Base64.getDecoder().decode(tokenData.getValue(TOKEN_KEY)), Charsets.UTF_8)
        val entry = Constants.Kubernetes.KUBECONFIG_ENTRY
        val kubeconfig =
            Kubeconfig().apply {
                apiVersion = "v1"
                kind = "Config"
                clusters =
                    listOf(
                        NamedCluster(
                            Cluster().apply {
                                server = endpoint
                                // Already base64 PEM, the form a kubeconfig records.
                                certificateAuthorityData = tokenData.getValue(CA_KEY)
                            },
                            entry,
                        ),
                    )
                users = listOf(NamedAuthInfo(entry, AuthInfo().apply { this.token = token }))
                contexts =
                    listOf(
                        NamedContext(
                            KubeContext().apply {
                                cluster = entry
                                user = entry
                            },
                            entry,
                        ),
                    )
                currentContext = entry
            }
        val file = WorkspaceKubeconfig.fileForWrite(workspace)
        file.writeTextAtomically(Serialization.asYaml(kubeconfig)) { staged ->
            Files.setPosixFilePermissions(staged.toPath(), PosixFilePermissions.fromString(OWNER_ONLY))
        }
        return file
    }

    /** Waits with the written kubeconfig until [nodeCount] nodes are `Ready`, and returns how many are. */
    private fun awaitNodesReady(
        kubeconfig: File,
        nodeCount: Int,
    ): Int =
        clientFactory.createClient(kubeconfig.toPath()).use { client ->
            pollUntilOrThrow(
                what = "$nodeCount Ready node(s)",
                timeout = timing.nodesReady,
                interval = timing.interval,
                isTransient = ::isUnreachable,
                done = { ready -> ready >= nodeCount },
            ) {
                client
                    .nodes()
                    .list()
                    .items
                    .count(::isReady)
            }
        }

    private companion object {
        const val TOKEN_KEY = "token"
        const val CA_KEY = "ca.crt"
        const val OWNER_ONLY = "rw-------"

        fun holdsToken(data: Map<String, String>): Boolean = TOKEN_KEY in data && CA_KEY in data

        fun isReady(node: Node): Boolean =
            node.status
                ?.conditions
                .orEmpty()
                .any { it.type == "Ready" && it.status == "True" }

        /** A new endpoint whose name does not resolve yet, or that refuses connections, is still coming up. */
        fun isUnreachable(failure: Throwable): Boolean = failure.causeChain().any { it is UnknownHostException || it is ConnectException }

        /** A connection or TLS handshake that got no answer in time: a new endpoint, or an address the endpoint drops. */
        fun isTimedOut(failure: Throwable): Boolean =
            failure.causeChain().any { it is SocketTimeoutException || it is ConnectTimeoutException || it is SslHandshakeTimeoutException }
    }
}
