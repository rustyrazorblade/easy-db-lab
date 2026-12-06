package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.kubernetes.WorkloadPod
import io.fabric8.kubernetes.client.dsl.ExecWatch
import io.fabric8.kubernetes.client.dsl.Execable
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayOutputStream

private val log = KotlinLogging.logger {}

private val SYSTEM_NAMESPACES = setOf("kube-system", "kube-public", "kube-node-lease")

/**
 * fabric8's vararg `exec`, taking the command as an array. It exists for detekt's SpreadOperator
 * rule: the reference passes the array as the vararg itself, where a spread (`exec(*argv)`) copies
 * it first and is flagged.
 */
private val execArgv: (Execable, Array<out String>) -> ExecWatch = Execable::exec

/**
 * The fabric8 adapter for [K8sPodOperations]: runs a command in a pod and lists the workload pods
 * outside the system namespaces. Each call opens its own client from [clientProvider] and closes it.
 */
class DefaultK8sPodOperations(
    private val clientProvider: K8sClientProvider,
) : K8sPodOperations {
    override fun execInPod(
        namespace: String,
        podName: String,
        command: List<String>,
    ): Result<String> =
        runCatching {
            log.info { "Executing in pod $podName: ${command.joinToString(" ")}" }
            clientProvider.createClient().use { client ->
                val output = ByteArrayOutputStream()
                val error = ByteArrayOutputStream()
                val execWatch =
                    execArgv(
                        client
                            .pods()
                            .inNamespace(namespace)
                            .withName(podName)
                            .writingOutput(output)
                            .writingError(error),
                        command.toTypedArray(),
                    )
                try {
                    val exitCode = execWatch.exitCode().get()
                    val stdout = output.toString(Charsets.UTF_8)
                    val stderr = error.toString(Charsets.UTF_8)
                    if (exitCode != 0) {
                        error("Command in pod $podName failed (exit $exitCode): $stderr")
                    }
                    stdout
                } finally {
                    execWatch.close()
                }
            }
        }

    override fun listWorkloadPods(): Result<List<WorkloadPod>> =
        runCatching {
            clientProvider.createClient().use { client ->
                client
                    .pods()
                    .inAnyNamespace()
                    .list()
                    .items
                    .filter { it.metadata.namespace !in SYSTEM_NAMESPACES }
                    .map { pod ->
                        val containerStatuses = pod.status?.containerStatuses ?: emptyList()
                        val readyCount = containerStatuses.count { it.ready }
                        val totalCount = containerStatuses.size
                        WorkloadPod(
                            namespace = pod.metadata.namespace,
                            name = pod.metadata.name,
                            nodeName = pod.spec?.nodeName.orEmpty(),
                            ready = "$readyCount/$totalCount",
                            status = pod.status?.phase ?: "Unknown",
                        )
                    }
            }
        }
}
