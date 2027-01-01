package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.RequireDocker
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.providers.docker.DockerClientInterface
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.LoadedTargetModule
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.VpcRestoreService
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.mock
import picocli.CommandLine.Command
import java.io.File

/**
 * The executor runs the gates in order and stops at the first that returns an exit code, clears
 * the tunnel outcome before any gate, runs the hooks only after success, and runs a profile setup
 * through the whole lifecycle (issue 896). The cases that build the production gates also pin their
 * order: SSH key and Docker after profile setup.
 */
class CommandExecutorGatesTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> = listOf(module { single { CommandFailureReporter(get(), emptyList()) } })

    private val executionOrder = mutableListOf<String>()
    private lateinit var events: List<Event>
    private lateinit var preflight: ProxyPreflight

    @BeforeEach
    fun setUp() {
        events = recordEvents(get<EventBus>())
        preflight =
            ProxyPreflight(
                get(),
                mock(),
                WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                context.workingDirectory,
            )
    }

    private val profileStore: ProfileStore get() = get()

    /**
     * The real executor over the test graph, with [profileSetup], optional replacement [gates] and
     * [hooks], and an optional [docker] provider in place of the fixture's mock.
     */
    private fun executor(
        profileSetup: ProfileSetupCommandProvider = ProfileSetupCommandProvider { error("profile setup must not run here") },
        gates: CommandGates? = null,
        hooks: PostSuccessHooks? = null,
        docker: DockerClientProvider? = null,
    ): DefaultCommandExecutor {
        val koin = getKoin()
        val store = profileStore
        declareGateInputs(
            koin,
            WorkspaceTargetCheck(
                koin.get(),
                store,
                ProfileAccess(store::load),
                koin.get(),
                ProfileFileCheck(context.easyDbLabUserDirectory),
                koin.get(),
            ) { context.activeProfile },
            preflight,
            profileSetup,
        )
        docker?.let { koin.declare(it, allowOverride = true) }
        return lifecycleExecutor(koin, gates ?: koin.get(), hooks ?: koin.get())
    }

    /** A gate that applies to every command, records [name] when it runs, and returns [code]. */
    private fun recordingGate(
        seen: MutableList<String>,
        name: String,
        code: Int?,
    ) = object : CommandGate {
        override fun applies(annotations: List<Annotation>): Boolean = true

        override fun check(call: GateCall): Int? {
            seen += name
            return code
        }
    }

    /** A hook for [TriggerBackup] commands that records the class name of each command it runs after. */
    private fun recordingHook(ranFor: MutableList<String>) =
        PostSuccessHooks(
            listOf(
                object : PostSuccessHook {
                    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is TriggerBackup }

                    override fun run(command: PicoCommand) {
                        ranFor += command::class.simpleName.orEmpty()
                    }
                },
            ),
        )

    /** Control: run every gate (`mapNotNull`) before taking the first code; `third` then runs. */
    @Test
    fun `the first gate that returns an exit code stops the later gates and the command`() {
        val seen = mutableListOf<String>()
        val gates =
            CommandGates(
                listOf(recordingGate(seen, "first", null), recordingGate(seen, "second", 4), recordingGate(seen, "third", null)),
            )

        val exitCode = executor(gates = gates).executeTopLevel(Plain { executionOrder.add("command") })

        assertThat(exitCode).isEqualTo(4)
        assertThat(seen).containsExactly("first", "second")
        assertThat(executionOrder).isEmpty()
    }

    /** Control: move `clear()` into `ProxyGate`; the earlier failure then survives a refused command. */
    @Test
    fun `the tunnel outcome is cleared even when the first gate refuses`() {
        val executor = executor(gates = CommandGates(listOf(recordingGate(mutableListOf(), "refuse", 4))))
        preflight.recordFailure(RuntimeException("an earlier command's tunnel failed"))

        executor.executeTopLevel(Plain { })

        assertThat(preflight.failure()).isNull()
    }

    /** Control: run the hooks on a non-zero exit too; the failing command is then listed. */
    @Test
    fun `hooks run only after success and only when they apply`() {
        val ranFor = mutableListOf<String>()
        val executor = executor(hooks = recordingHook(ranFor))

        executor.executeTopLevel(BackingUp())
        executor.executeTopLevel(FailingBackingUp())
        executor.executeTopLevel(Plain { })

        assertThat(ranFor).containsExactly("BackingUp")
    }

    /**
     * Issue 896: the setup that a command with no set-up profile starts runs through the full
     * lifecycle, so its post-success hooks run, and then the process says to retry and exits 0.
     * `ExitCalled` unwinds through `runTopLevel`'s `finally`, which the real `exitProcess` never
     * does, so this test asserts nothing about cleanup.
     *
     * Control: pass `{ it.call() }` as the gate's runner; the hook then never runs for the setup.
     */
    @Test
    fun `a command with no set-up profile runs setup through the full lifecycle, then says to retry and exits 0`() {
        profileStore.file.delete()
        val ranFor = mutableListOf<String>()
        val executor = executor(ProfileSetupCommandProvider { SucceedingSetup() }, hooks = recordingHook(ranFor))

        assertThatThrownBy { executor.executeTopLevel(NeedsProfile()) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isZero() }

        assertThat(executionOrder).containsExactly("setup")
        assertThat(ranFor).containsExactly("SucceedingSetup")
        assertThat(events).contains(Event.Command.RetryInstruction)
    }

    /** Control: put `TargetModulesGate` before `ProfileSetupGate`; the load then fails before setup runs. */
    @Test
    fun `a command whose profile is not set up loads no target module`() {
        profileStore.file.delete()
        val executor =
            executor(
                ProfileSetupCommandProvider {
                    executionOrder.add("setup")
                    RefusingSetup()
                },
            )

        val exitCode = executor.executeTopLevel(NeedsProfile())

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(executionOrder).containsExactly("setup")
        assertThat(getKoin().getOrNull<LoadedTargetModule>()).isNull()
    }

    /** Control: build the restore service when `EnvVpcRestore` is built; the executor then fails to build. */
    @Test
    fun `a targeted top-level command with no restore variable exits 0 with a throwing VpcRestoreService binding`() {
        val refusing = module { single<VpcRestoreService> { error("the restore service was built") } }
        getKoin().loadModules(listOf(refusing), allowOverride = true)

        assertThat(executor().executeTopLevel(Plain { executionOrder.add("command") })).isZero()
        assertThat(executionOrder).containsExactly("command")
    }

    /** Control: delete `SshKeyGate` from the production list; the command then runs. */
    @Test
    fun `a command that needs an SSH key exits 1 without it and does not run`() {
        File(profileStore.sshKeyPath).delete()

        assertThatThrownBy { executor().executeTopLevel(NeedsKey()) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isEqualTo(Constants.ExitCodes.ERROR) }

        assertThat(executionOrder).isEmpty()
        assertThat(events).contains(Event.Command.SshKeyMissing(profileStore.sshKeyPath))
    }

    /** Control: delete `DockerGate` from the production list; the command then runs. */
    @Test
    fun `a command that needs Docker exits 1 when Docker does not answer`() {
        val silentDocker =
            object : DockerClientProvider {
                override fun getDockerClient(): DockerClientInterface = error("Docker is not running")
            }

        assertThatThrownBy { executor(docker = silentDocker).executeTopLevel(NeedsDocker()) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isEqualTo(Constants.ExitCodes.ERROR) }

        assertThat(executionOrder).isEmpty()
        assertThat(events).contains(Event.Command.DockerNotAvailable)
    }

    /** Control: put `SshKeyGate` before `ProfileSetupGate`; the missing key then ends the run with exit 1 before setup. */
    @Test
    fun `a command that needs a profile and a key runs setup first when it has neither`() {
        profileStore.file.delete()
        File(profileStore.sshKeyPath).delete()
        val executor = executor(ProfileSetupCommandProvider { SucceedingSetup() })

        assertThatThrownBy { executor.executeTopLevel(NeedsProfileAndKey()) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isZero() }

        assertThat(executionOrder).containsExactly("setup")
        assertThat(events.filterIsInstance<Event.Command.SshKeyMissing>()).isEmpty()
    }

    /**
     * A backup hook that cannot read `state.json` fails the command, and the failure is reported once.
     *
     * Control: catch and drop a hook failure in the executor; the exit code is then 0.
     */
    @Test
    fun `a backup hook that cannot read the state fails the command once`() {
        File(context.workingDirectory, "state.json").writeText("{")

        val exitCode = executor().executeTopLevel(TargetLessBackup())

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(executionOrder).containsExactly("command")
        val errors = events.filterIsInstance<Event.Command.ExecutionError>()
        assertThat(errors).hasSize(1)
        assertThat(errors.single().error).contains("Cannot parse the cluster state")
    }

    /** A command that needs nothing and runs [action]. */
    @Command(name = "plain")
    inner class Plain(
        private val action: () -> Unit,
    ) : PicoBaseCommand() {
        override fun execute() = action()
    }

    /** A command that needs a set-up profile; it records `command` when it runs. */
    @RequireProfileSetup
    @Command(name = "needs-profile")
    inner class NeedsProfile : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("command")
        }
    }

    /** A command that needs the profile's SSH key; it records `command` when it runs. */
    @RequireSSHKey
    @Command(name = "needs-key")
    inner class NeedsKey : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("command")
        }
    }

    /** A command that needs Docker; it records `command` when it runs. */
    @RequireDocker
    @Command(name = "needs-docker")
    inner class NeedsDocker : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("command")
        }
    }

    /** A command that needs a set-up profile and its SSH key, as `up` does. */
    @RequireProfileSetup
    @RequireSSHKey
    @Command(name = "needs-profile-and-key")
    inner class NeedsProfileAndKey : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("command")
        }
    }

    /** A [TargetLess] [TriggerBackup] command, so no gate reads `state.json` before the backup hook. */
    @TargetLess
    @TriggerBackup
    @Command(name = "target-less-backup")
    inner class TargetLessBackup : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("command")
        }
    }

    /** A [TriggerBackup] command that succeeds. */
    @TriggerBackup
    @Command(name = "backing-up")
    inner class BackingUp : PicoBaseCommand() {
        override fun execute() = Unit
    }

    /** A [TriggerBackup] command that fails. */
    @TriggerBackup
    @Command(name = "failing-backing-up")
    inner class FailingBackingUp : PicoBaseCommand() {
        override fun execute(): Unit = throw CommandFailedException("the command failed")
    }

    /** A stand-in for `profile setup` that refuses after reporting why. */
    @TargetLess
    @Command(name = "refusing-setup")
    inner class RefusingSetup : PicoBaseCommand() {
        override fun execute(): Unit = throw CommandFailedException("setup refused")
    }

    /** A setup that succeeds and carries [TriggerBackup], so a hook shows it ran through the lifecycle. */
    @TargetLess
    @TriggerBackup
    @Command(name = "succeeding-setup")
    inner class SucceedingSetup : PicoBaseCommand() {
        override fun execute() {
            executionOrder.add("setup")
        }
    }
}
