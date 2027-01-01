package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureInfrastructure
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureStatusSections
import com.rustyrazorblade.easydblab.services.lifecycle.fixtureLifecycleModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.koin.core.module.Module
import org.koin.test.get
import picocli.CommandLine

/**
 * On a managed destination, `init` and `down` refuse every option that only a VM destination has,
 * name it, and change nothing; `--open` and `--no-open` reach the target as given, and neither
 * leaves the choice to the target; and `init --clean` refuses to delete a state that still records the
 * cluster's infrastructure. The cases are written out here, not read from [VmOnlyOptions], so a row
 * dropped from that table fails its case.
 */
class ManagedInitTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> = ManagedWorkspace.modules()

    private val provisioning = FixtureClusterProvisioning { ManagedWorkspace.ACCESS }
    private val teardown = FixtureClusterTeardown()
    private lateinit var executor: DefaultCommandExecutor

    @BeforeEach
    fun declareManagedWorkspace() {
        ManagedWorkspace.declare(
            getKoin(),
            listOf(ManagedWorkspace.plugin { fixtureLifecycleModule(provisioning, teardown, FixtureStatusSections(emptyList())) }),
        )
        executor = ManagedWorkspace.executor(getKoin())
    }

    private fun run(command: PicoCommand): Int = executor.executeTopLevel(command)

    private fun <C : Any> parsed(
        command: C,
        args: List<String>,
    ): C = command.also { CommandLine(it).parseArgs(*args.toTypedArray()) }

    @ParameterizedTest(name = "init {0}")
    @MethodSource("refusedInit")
    fun `init refuses an option only a VM destination has, names it and writes nothing`(
        args: List<String>,
        label: String,
    ) {
        assertThat(run(parsed(Init(), args))).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(ManagedWorkspace.shown(getKoin())).contains("init refused: $label")
        assertThat(context.workspaceFile(CLUSTER_STATE)).doesNotExist()
        assertThat(provisioning.requests).isEmpty()
    }

    @ParameterizedTest(name = "down {0}")
    @MethodSource("refusedDown")
    fun `down refuses an option only a VM destination has, names it and tears nothing down`(
        args: List<String>,
        label: String,
    ) {
        assertThat(run(parsed(Down(), args + "--auto-approve"))).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(ManagedWorkspace.shown(getKoin())).contains("down refused: $label")
        assertThat(teardown.requests).isEmpty()
    }

    @ParameterizedTest(name = "init {0}")
    @MethodSource("endpointChoices")
    fun `the endpoint choice reaches the target as given, and no choice leaves the target's default`(
        args: List<String>,
        open: Boolean?,
    ) {
        assertThat(run(parsed(Init(), listOf("lab") + args))).isZero()

        assertThat(provisioning.requests.single().open).isEqualTo(open)
    }

    @Test
    fun `init --clean refuses while the state records the cluster's infrastructure`() {
        assertThat(run(Init().apply { name = "lab" })).isZero()
        get<ClusterStateManager>().update { it.updateInfrastructure { FixtureInfrastructure("lab") } }

        assertThat(run(Init().apply { clean = true })).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(ManagedWorkspace.shown(getKoin())).contains("init --clean refused")
        assertThat(get<ClusterStateManager>().load().target?.infrastructure).isEqualTo(FixtureInfrastructure("lab"))
    }

    @Test
    fun `init --clean replaces a state that records no infrastructure`() {
        assertThat(run(Init().apply { name = "lab" })).isZero()

        val again =
            Init().apply {
                clean = true
                name = "next"
            }

        assertThat(run(again)).isZero()

        assertThat(get<ClusterStateManager>().load().name).isEqualTo("next")
    }

    companion object {
        @JvmStatic
        fun refusedInit(): List<Arguments> =
            listOf(
                Arguments.of(listOf("--app", "1"), "--app"),
                Arguments.of(listOf("--app.count", "2"), "--app"),
                Arguments.of(listOf("--app.instance-type", "c5.large"), "--app.instance-type"),
                Arguments.of(listOf("--stress-instance", "c5.large"), "--app.instance-type"),
                Arguments.of(listOf("--vpc", "vpc-0abc"), "--vpc"),
                Arguments.of(listOf("--ami", "ami-0abc"), "--ami"),
                Arguments.of(listOf("--cidr", "10.20.0.0/16"), "--cidr"),
                Arguments.of(listOf("--cni", "flannel"), "--cni"),
                Arguments.of(listOf("--ebs.type", "gp3"), "--ebs.type"),
                Arguments.of(listOf("--ebs.size", "500"), "--ebs.size"),
                Arguments.of(listOf("--ebs.iops", "3000"), "--ebs.iops"),
                Arguments.of(listOf("--ebs.throughput", "250"), "--ebs.throughput"),
                Arguments.of(listOf("--ebs.optimized"), "--ebs.optimized"),
                Arguments.of(listOf("--spark.enable"), "--spark.enable"),
                Arguments.of(listOf("--opensearch.enable"), "--opensearch.enable"),
                Arguments.of(listOf("--no-tailscale"), "--no-tailscale"),
                Arguments.of(listOf("--tenant", "team-a"), "--tenant"),
                Arguments.of(listOf("--redirect-telemetry", "obs.example.com"), "--redirect-telemetry"),
                Arguments.of(listOf("--redirect-metrics-endpoint", "http://m.example.com/push"), "--redirect-metrics-endpoint"),
                Arguments.of(listOf("--redirect-logs-endpoint", "http://l.example.com/push"), "--redirect-logs-endpoint"),
                Arguments.of(listOf("--redirect-traces-endpoint", "t.example.com:4317"), "--redirect-traces-endpoint"),
                Arguments.of(listOf("--redirect-profiles-endpoint", "http://p.example.com"), "--redirect-profiles-endpoint"),
            )

        @JvmStatic
        fun endpointChoices(): List<Arguments> =
            listOf(
                Arguments.of(emptyList<String>(), null),
                Arguments.of(listOf("--open"), true),
                Arguments.of(listOf("--no-open"), false),
            )

        @JvmStatic
        fun refusedDown(): List<Arguments> =
            listOf(
                Arguments.of(listOf("--all"), "--all"),
                Arguments.of(listOf("--packer"), "--packer"),
                Arguments.of(listOf("vpc-0abc"), "VPC id"),
            )
    }
}
