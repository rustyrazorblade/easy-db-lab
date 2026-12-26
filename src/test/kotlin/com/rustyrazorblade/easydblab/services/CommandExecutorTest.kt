package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.annotations.BindsWorkspace
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.PreviewWorkspace
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.profile.ProfileShow
import com.rustyrazorblade.easydblab.commands.profile.ProfileUse
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureStatus
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.providers.docker.DockerErrorHandler
import com.rustyrazorblade.easydblab.providers.docker.DockerException
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.proxy.DefaultProxyAvailability
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyAvailability
import com.rustyrazorblade.easydblab.proxy.ProxyEnvFile
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import picocli.CommandLine.Command
import java.io.File
import java.rmi.RemoteException
import java.time.Clock
import java.time.ZoneOffset

/**
 * Test suite for CommandExecutor.
 *
 * Tests the command lifecycle execution including:
 * - Immediate execution with execute { }
 * - Deferred execution with schedule { }
 * - Command chaining and order
 * - Post-success actions (@TriggerBackup)
 * - Failure handling in command chains
 */
class CommandExecutorTest : BaseKoinTest() {
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var mockBackupRestoreService: BackupRestoreService
    private lateinit var mockDockerClientProvider: DockerClientProvider
    private lateinit var mockResourceManager: ResourceManager
    private lateinit var mockSocksProxyService: SocksProxyService
    private lateinit var proxyAvailability: ProxyAvailability
    private lateinit var commandExecutor: DefaultCommandExecutor

    // Track command execution order
    private val executionOrder = mutableListOf<String>()

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
                single<BackupRestoreService> { mockBackupRestoreService }
                single<DockerClientProvider> { mockDockerClientProvider }
                single<ResourceManager> { mockResourceManager }
                single<SocksProxyService> { mockSocksProxyService }
                single { CommandFailureReporter(eventBus, listOf(DockerErrorHandler())) }
            },
        )

    private val emitted = mutableListOf<Event>()
    private val eventBus =
        EventBus().also {
            it.addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        emitted.add(envelope.event)
                    }

                    override fun close() {
                        // Nothing to release.
                    }
                },
            )
        }

    @BeforeEach
    fun setupMocks() {
        executionOrder.clear()
        mockClusterStateManager = mock()
        mockBackupRestoreService = mock()
        mockDockerClientProvider = mock()
        mockResourceManager = mock()
        mockSocksProxyService = mock()
        proxyAvailability = DefaultProxyAvailability()

        commandExecutor = executorWith(ProfileSetupCommandProvider { error("profile setup must not run here") })
    }

    /**
     * An executor over the real test profile store, running [profileSetup] when a profile is not set
     * up; [interactive] makes it the REPL's.
     */
    private fun executorWith(
        profileSetup: ProfileSetupCommandProvider,
        interactive: Boolean = false,
    ) = DefaultCommandExecutor(
        context = context.copy(isInteractive = interactive),
        clusterStateManager = mockClusterStateManager,
        requirementCheckDeps =
            RequirementCheckDeps(
                profileStore = profileStore,
                dockerClientProvider = mockDockerClientProvider,
                workspaceTarget =
                    WorkspaceTargetCheck(
                        mockClusterStateManager,
                        profileStore,
                        ProfileAccess(profileStore::load),
                        eventBus,
                        ProfileFileCheck(context.easyDbLabUserDirectory),
                        workspaceBinding,
                    ) {
                        context.activeProfile
                    },
                savedProfiles = getKoin().get(),
                binding = workspaceBinding,
            ),
        resourceManager = mockResourceManager,
        eventBus = eventBus,
        proxyPreflight =
            ProxyPreflight(
                mockClusterStateManager,
                mockSocksProxyService,
                WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                context.workingDirectory,
            ),
        proxyAvailability = proxyAvailability,
        profileSetupProvider = profileSetup,
    )

    private val profileStore: ProfileStore get() = getKoin().get()

    private val localState: WorkspaceLocalStateFile get() = WorkspaceLocalStateFile(context.workingDirectory)

    private val workspaceBinding: WorkspaceBinding
        get() = WorkspaceBinding(eventBus, localState, mockClusterStateManager, getKoin().get())

    /** Thrown by the stand-in setup command; an Error, so the executor's failure reporting lets it out. */
    private class SetupRan : Error("profile setup ran")

    /** The workspace holds [state], set up with the active profile as `init` leaves it. */
    private fun seedBoundWorkspace(state: ClusterState) {
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(state)
        localState.bind(context.activeProfile.name)
    }

    private fun earlierFile(content: String) {
        profileStore.file.delete()
        profileStore.legacyFile.writeText(content)
    }

    // ========== PREVIEW GATE ==========

    /**
     * Only a new-profile setup and `init` read the preview gate: a profile-requiring command on a
     * saved preview profile runs whether the gate is unset or names an unknown type.
     *
     * Control: read `PreviewDestinations.enabled()` in the executor; the unset case refuses `fix` and
     * the `bogus` case fails on the unknown entry.
     */
    @ParameterizedTest(name = "gate: {0}")
    @NullSource
    @ValueSource(strings = ["bogus"])
    fun `a command on a saved preview profile runs whatever the gate says`(gate: String?) {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(), gate)
        val executor = executorWith(ProfileSetupCommandProvider { TestCommand { throw SetupRan() } })

        val exitCode = executor.executeTopLevel(ProfileRequiringCommand { executionOrder.add(profileStore.load().destination.kind) })

        assertThat(exitCode).isZero()
        assertThat(executionOrder).containsExactly("fix")
    }

    // ========== PROFILE REQUIREMENT TESTS ==========

    /**
     * A `default-profile` that cannot be read stops every workspace command, so the two commands
     * that show and repair it must run through the executor anyway.
     *
     * Control: remove `@TargetLess` from `ProfileUse`; the workspace check then refuses it.
     */
    @Test
    fun `with a bad default-profile, profile use --global runs through the executor and rewrites the file, and profile show runs`() {
        val accountDefault = AccountDefaultProfile(context.easyDbLabUserDirectory)
        accountDefault.file.writeText("../x\n")
        TestProfiles.storeWith(File(context.profilesDir, "lab"))

        assertThat(commandExecutor.executeTopLevel(ProfileShow())).isZero()
        assertThat(
            commandExecutor.executeTopLevel(
                ProfileUse().also {
                    it.name = "lab"
                    it.global = true
                },
            ),
        ).isZero()

        assertThat(accountDefault.read()).isEqualTo(StoredProfileName.Found("lab"))
    }

    /**
     * An earlier release's file without credentials is not a set-up profile: a profile-requiring
     * command runs setup first instead of failing later on a missing credential.
     *
     * Control: make isSetup true whenever either file exists; the command runs and SetupRan is not thrown.
     */
    @Test
    fun `profile required command runs setup for an earlier file without credentials`() {
        earlierFile("email: someone@example.com\nregion: us-west-2\nawsProfile: \"\"\nawsAccessKey: \"\"\nawsSecret: \"\"\n")
        val executor = executorWith(ProfileSetupCommandProvider { TestCommand { throw SetupRan() } })

        assertThatThrownBy { executor.execute { ProfileRequiringCommand { executionOrder.add("command") } } }
            .isInstanceOf(SetupRan::class.java)
        assertThat(executionOrder).isEmpty()
    }

    /**
     * An earlier release's file that holds credentials is set up: the command runs, and its first
     * read converts the file.
     *
     * Control: make isSetup check only profile.yaml; setup runs and SetupRan is thrown.
     */
    @Test
    fun `profile required command runs directly for an earlier file with credentials`() {
        earlierFile("email: someone@example.com\nregion: us-west-2\nawsProfile: lab\n")
        val executor = executorWith(ProfileSetupCommandProvider { TestCommand { throw SetupRan() } })

        val exitCode = executor.execute { ProfileRequiringCommand { executionOrder.add(profileStore.load().email) } }

        assertThat(exitCode).isZero()
        assertThat(executionOrder).containsExactly("someone@example.com")
        assertThat(profileStore.file).exists()
    }

    /** What a workspace's `state.local.json` holds, and the refusal it gives before setup, or null when setup starts. */
    enum class WorkspaceProfileCase(
        val content: String?,
        val refusal: Class<out Event>?,
    ) {
        NAMES_ANOTHER_PROFILE("""{"profile": "qa-b"}""", Event.Setup.WorkspaceBindingRefused::class.java),
        CANNOT_BE_READ("""{"profile": """, Event.Setup.ProfileFileUnreadable::class.java),
        NAMES_THE_ACTIVE_PROFILE("""{"profile": "${TestProfiles.DEFAULT_PROFILE_NAME}"}""", null),
        ABSENT(null, Event.Setup.WorkspaceProfileMissing::class.java),
    }

    /**
     * The workspace check runs before profile setup, so a setup never starts for a profile the
     * workspace refuses: a `state.local.json` that names another profile, cannot be read or is missing
     * beside a `state.json` fails the command with its refusal. One that names the active profile lets setup start,
     * in a workspace at another location too: before setup only the profile name is compared, and
     * setup exits the process, so the next invocation compares the location.
     *
     * Control: run the workspace check after the setup branch again; the three refusal rows run setup.
     */
    @ParameterizedTest(name = "state.local.json {0}")
    @EnumSource(WorkspaceProfileCase::class)
    fun `the workspace's profile is checked before profile setup starts`(case: WorkspaceProfileCase) {
        profileStore.file.delete()
        case.content?.let { File(context.workingDirectory, Constants.Workspace.LOCAL_STATE_FILE).writeText(it) }
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(name = "test", target = TestProfiles.awsTarget(region = "eu-west-1")),
        )
        val executor = executorWith(ProfileSetupCommandProvider { TargetLessSetup() })
        val command = ProfileRequiringCommand { executionOrder.add("command") }

        when (val refusal = case.refusal) {
            null -> assertThatThrownBy { executor.executeTopLevel(command) }.isInstanceOf(SetupRan::class.java)
            else -> {
                assertThat(executor.executeTopLevel(command)).isEqualTo(Constants.ExitCodes.ERROR)
                assertThat(emitted).anyMatch(refusal::isInstance)
                assertThat(emitted).noneMatch { it is Event.Setup.ProfileNotSetUp }
            }
        }
        assertThat(executionOrder).isEmpty()
    }

    /**
     * A broken `default-profile` left the built-in profile active, which is not set up. The command
     * fails on the file, naming `profile use`, before a setup could start for the wrong profile; in
     * the REPL too, which must survive it.
     *
     * The setup stand-in is [TargetLess], as the real one is, so its own run skips the check.
     *
     * Control: run the `default-profile` check after the setup branch again; setup runs and the
     * file is never named.
     */
    @ParameterizedTest(name = "interactive: {0}")
    @ValueSource(booleans = [false, true])
    fun `a broken default-profile fails a profile-requiring command before setup starts`(interactive: Boolean) {
        profileStore.file.delete()
        AccountDefaultProfile(context.easyDbLabUserDirectory).file.writeText("../x\n")
        val executor = executorWith(ProfileSetupCommandProvider { TargetLessSetup() }, interactive)

        val exitCode = executor.executeTopLevel(ProfileRequiringCommand { executionOrder.add("command") })

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(executionOrder).isEmpty()
        assertThat(emitted.filterIsInstance<Event.Setup.ProfileFileUnreadable>().map { it.source })
            .containsExactly(ProfileSource.ACCOUNT_DEFAULT)
        assertThat(emitted).noneMatch { it is Event.Command.RetryInstruction }
    }

    /**
     * A profile setup that runs for a command and fails has reported why: the command fails with the
     * setup's exit code, does not run, and nothing says to run it again. In the REPL the process
     * must not exit.
     *
     * Control: on a failed setup, go on to the command instead of returning the exit code; the
     * command then runs and exits 0.
     */
    @ParameterizedTest(name = "interactive: {0}")
    @ValueSource(booleans = [false, true])
    fun `a profile setup that fails fails the command with its exit code and no retry line`(interactive: Boolean) {
        profileStore.file.delete()
        val executor = executorWith(ProfileSetupCommandProvider { RefusingSetup() }, interactive)

        val exitCode = executor.executeTopLevel(ProfileRequiringCommand { executionOrder.add("command") })

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(executionOrder).isEmpty()
        assertThat(emitted).noneMatch { it is Event.Command.RetryInstruction }
    }

    /**
     * Before setup starts for a profile that is not set up, the executor names the profile, its
     * source and the saved profiles; a first run, with nothing saved, gets no such line.
     *
     * Control: drop the announcement (the saved row fails); emit it always (the empty row fails).
     */
    @ParameterizedTest(name = "another profile saved: {0}")
    @ValueSource(booleans = [true, false])
    fun `a profile that is not set up is named with its source before setup starts`(otherSaved: Boolean) {
        profileStore.file.delete()
        if (otherSaved) TestProfiles.storeWith(File(context.profilesDir, "lab"))
        val executor = executorWith(ProfileSetupCommandProvider { TestCommand { throw SetupRan() } })

        assertThatThrownBy { executor.execute { ProfileRequiringCommand() } }.isInstanceOf(SetupRan::class.java)

        val announced = emitted.filterIsInstance<Event.Setup.ProfileNotSetUp>()
        if (otherSaved) {
            assertThat(announced).containsExactly(
                Event.Setup.ProfileNotSetUp(TestProfiles.DEFAULT_PROFILE_NAME, ProfileSource.BUILT_IN, listOf("lab")),
            )
        } else {
            assertThat(announced).isEmpty()
        }
    }

    // ========== WORKSPACE BINDING ==========

    /**
     * A [BindsWorkspace] command binds an unbound directory before the setup gate, so the setup's exit
     * keeps the binding; a command without the marker writes no file.
     *
     * Control: bind after the setup gate (the marked row fails: no file); bind for every command (the
     * unmarked row fails: a file).
     */
    @ParameterizedTest(name = "marked: {0}")
    @ValueSource(booleans = [true, false])
    fun `only a command marked to bind writes the binding, and before the setup gate`(marked: Boolean) {
        profileStore.file.delete()
        val executor = executorWith(ProfileSetupCommandProvider { TestCommand { throw SetupRan() } })
        val command = if (marked) BindingCommand() else ProfileRequiringCommand()

        assertThatThrownBy { executor.execute { command } }.isInstanceOf(SetupRan::class.java)

        val expected =
            if (marked) StoredProfileName.Found(context.activeProfile.name) else StoredProfileName.Absent
        assertThat(localState.read()).isEqualTo(expected)
    }

    // ========== EXECUTE IMMEDIATE TESTS ==========

    @Test
    fun `execute should run command immediately and return exit code`() {
        // When
        val exitCode =
            commandExecutor.execute {
                TestCommand { executionOrder.add("command1") }
            }

        // Then
        assertThat(exitCode).isEqualTo(0)
        assertThat(executionOrder).containsExactly("command1")
    }

    @Test
    fun `execute should return non-zero exit code on failure`() {
        // When
        val exitCode =
            commandExecutor.execute {
                FailingCommand()
            }

        // Then
        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
    }

    @Test
    fun `a command that already reported its failure exits non-zero without a second error report`() {
        val exitCode = commandExecutor.execute { ReportedFailureCommand() }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `a failure in top-level dispatch outside the lifecycle is reported once and not thrown`() {
        whenever(mockResourceManager.closeAll()).thenThrow(IllegalStateException("close failed"))

        val exitCode = commandExecutor.executeTopLevel(TestCommand())

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("close failed")
    }

    @Test
    fun `a failed command whose cleanup also fails is reported once, for the command`() {
        whenever(mockResourceManager.closeAll()).thenThrow(IllegalStateException("close failed"))

        val exitCode = commandExecutor.executeTopLevel(FailingCommand())

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("Command failed intentionally")
            .doesNotContain("close failed")
    }

    @Test
    fun `a command that already reported its failure gets no report for a failed cleanup`() {
        whenever(mockResourceManager.closeAll()).thenThrow(IllegalStateException("close failed"))

        val exitCode = commandExecutor.executeTopLevel(ReportedFailureCommand())

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    /**
     * A window the user typed that does not read is printed once, as the parser's message, and fails
     * the command with no execution error that would repeat it under exception class names.
     *
     * Control: resolve the window without `readingTime`; the executor emits an execution error and
     * prints nothing of its own.
     */
    @Test
    fun `an unreadable time window is printed once and fails without an execution error`() {
        val printed =
            captureStdout {
                assertThat(commandExecutor.execute { WindowCommand() }).isEqualTo(Constants.ExitCodes.ERROR)
            }

        val message = "--since cannot be combined with --start"
        assertThat(printed).contains(message)
        assertThat(printed.split(message)).hasSize(2)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `an unexpected failure is reported as an execution error`() {
        commandExecutor.execute { FailingCommand() }

        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).hasSize(1)
    }

    @Test
    fun `an error in the JVM is not swallowed as a command failure`() {
        assertThatThrownBy { commandExecutor.execute { OutOfMemoryCommand() } }
            .isInstanceOf(OutOfMemoryError::class.java)

        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `a docker failure from a command is reported as unavailable with the check-docker remedy`() {
        val exitCode =
            commandExecutor.execute {
                ThrowingCommand(
                    com.rustyrazorblade.easydblab.providers.docker.DockerException(
                        "Error pulling image x:1",
                        java.net.ConnectException("Connection refused"),
                    ),
                )
            }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        val event = emitted.filterIsInstance<Event.Command.ProviderError>().single()
        assertThat(event.kind).isEqualTo(ProviderErrorKind.UNAVAILABLE)
        assertThat(event.toDisplayString()).contains("Docker is running")
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `a docker 404 keeps its own message and gets no check-docker remedy`() {
        commandExecutor.execute {
            ThrowingCommand(
                com.rustyrazorblade.easydblab.providers.docker.DockerException(
                    "Failed to start container abc",
                    com.github.dockerjava.api.exception
                        .NotFoundException("No such container: abc"),
                ),
            )
        }

        assertThat(emitted.filterIsInstance<Event.Command.ProviderError>()).isEmpty()
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("No such container: abc")
            .doesNotContain("Docker is running")
    }

    @Test
    fun `an illegal argument shows its message in the execution error`() {
        commandExecutor.execute { ThrowingCommand(IllegalArgumentException("bad node count 0")) }

        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("IllegalArgumentException")
            .contains("bad node count 0")
    }

    @Test
    fun `an illegal state shows its message in the execution error`() {
        commandExecutor.execute { ThrowingCommand(IllegalStateException("cluster is down")) }

        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("IllegalStateException")
            .contains("cluster is down")
    }

    @Test
    fun `a remote failure shows its message in the execution error`() {
        commandExecutor.execute { ThrowingCommand(RemoteException("Remote command failed (1): ls")) }

        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>().single().error)
            .contains("RemoteException")
            .contains("Remote command failed (1): ls")
    }

    @Test
    fun `an Error in top-level dispatch is rethrown, not reported as an execution error`() {
        whenever(mockResourceManager.closeAll()).thenThrow(OutOfMemoryError("heap"))

        assertThatThrownBy { commandExecutor.executeTopLevel(TestCommand()) }
            .isInstanceOf(OutOfMemoryError::class.java)
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `an interrupt in top-level dispatch keeps the interrupt flag and is not reported`() {
        // Kotlin does not declare checked exceptions, so Mockito needs an answer to throw one.
        whenever(mockResourceManager.closeAll()).thenAnswer { throw InterruptedException("stopped") }

        try {
            assertThatThrownBy { commandExecutor.executeTopLevel(TestCommand()) }
                .isInstanceOf(InterruptedException::class.java)

            assertThat(Thread.currentThread().isInterrupted).isTrue()
        } finally {
            Thread.interrupted()
        }
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    @Test
    fun `an interrupt inside a command keeps the interrupt flag and is not reported`() {
        try {
            assertThatThrownBy { commandExecutor.execute { ThrowingCommand(InterruptedException("stopped")) } }
                .isInstanceOf(InterruptedException::class.java)

            assertThat(Thread.currentThread().isInterrupted).isTrue()
        } finally {
            Thread.interrupted()
        }
        assertThat(emitted.filterIsInstance<Event.Command.ExecutionError>()).isEmpty()
    }

    // ========== SCHEDULE DEFERRED TESTS ==========

    @Test
    fun `schedule should defer command execution until after current command lifecycle`() {
        // Given - a command that schedules another command
        val parentCommand =
            TestCommand {
                executionOrder.add("parent_before_schedule")
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("scheduled") }
                }
                executionOrder.add("parent_after_schedule")
            }

        // When
        val exitCode = commandExecutor.executeTopLevel(parentCommand)

        // Then
        assertThat(exitCode).isEqualTo(0)
        // Parent should complete fully before scheduled command runs
        assertThat(executionOrder).containsExactly(
            "parent_before_schedule",
            "parent_after_schedule",
            "scheduled",
        )
    }

    @Test
    fun `a command interrupted after it schedules another leaves nothing for the next top-level command`() {
        val interrupted =
            TestCommand {
                commandExecutor.schedule { TestCommand { executionOrder.add("scheduled") } }
                throw InterruptedException("Ctrl-C")
            }

        try {
            assertThatThrownBy { commandExecutor.executeTopLevel(interrupted) }
                .isInstanceOf(InterruptedException::class.java)
        } finally {
            Thread.interrupted()
        }
        val exitCode = commandExecutor.executeTopLevel(TestCommand { executionOrder.add("next") })

        assertThat(exitCode).isEqualTo(0)
        assertThat(executionOrder).containsExactly("next")
    }

    @Test
    fun `a command that fails after it schedules another runs neither it nor leaves it for the next command`() {
        val failing =
            TestCommand {
                commandExecutor.schedule { TestCommand { executionOrder.add("scheduled") } }
                error("broken")
            }

        val failedExit = commandExecutor.executeTopLevel(failing)
        val nextExit = commandExecutor.executeTopLevel(TestCommand { executionOrder.add("next") })

        assertThat(failedExit).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(nextExit).isEqualTo(0)
        assertThat(executionOrder).containsExactly("next")
    }

    @Test
    fun `multiple scheduled commands should run in order`() {
        // Given - a command that schedules multiple commands
        val parentCommand =
            TestCommand {
                executionOrder.add("parent")
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("first") }
                }
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("second") }
                }
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("third") }
                }
            }

        // When
        val exitCode = commandExecutor.executeTopLevel(parentCommand)

        // Then
        assertThat(exitCode).isEqualTo(0)
        assertThat(executionOrder).containsExactly("parent", "first", "second", "third")
    }

    @Test
    fun `failure in scheduled command should stop chain and return error code`() {
        // Given - a command that schedules a failing command followed by another
        val parentCommand =
            TestCommand {
                executionOrder.add("parent")
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("first") }
                }
                commandExecutor.schedule {
                    FailingCommand().also { executionOrder.add("failing") }
                }
                commandExecutor.schedule {
                    TestCommand { executionOrder.add("should_not_run") }
                }
            }

        // When
        val exitCode = commandExecutor.executeTopLevel(parentCommand)

        // Then
        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        // Third command should not run after failure
        assertThat(executionOrder).containsExactly("parent", "first", "failing")
        assertThat(executionOrder).doesNotContain("should_not_run")
    }

    // ========== NESTED SCHEDULING TESTS ==========

    @Test
    fun `scheduled commands can schedule additional commands`() {
        // Given - nested scheduling
        val parentCommand =
            TestCommand {
                executionOrder.add("parent")
                commandExecutor.schedule {
                    TestCommand {
                        executionOrder.add("first")
                        commandExecutor.schedule {
                            TestCommand { executionOrder.add("nested") }
                        }
                    }
                }
            }

        // When
        val exitCode = commandExecutor.executeTopLevel(parentCommand)

        // Then
        assertThat(exitCode).isEqualTo(0)
        assertThat(executionOrder).containsExactly("parent", "first", "nested")
    }

    // ========== BACKUP TRIGGER TESTS ==========

    @Test
    fun `execute should trigger backup for command with TriggerBackup annotation`() {
        // Given
        val state = ClusterState(name = "test", s3Bucket = "test-bucket", target = TestProfiles.awsTarget())
        seedBoundWorkspace(state)
        whenever(mockBackupRestoreService.backupChanged(any(), any()))
            .thenReturn(
                Result.success(
                    IncrementalBackupResult(
                        filesChecked = 0,
                        filesUploaded = 0,
                        filesSkipped = 0,
                        updatedHashes = emptyMap(),
                    ),
                ),
            )

        // When
        val exitCode =
            commandExecutor.execute {
                BackupTriggeringCommand { executionOrder.add("backup_command") }
            }

        // Then
        assertThat(exitCode).isEqualTo(0)
        verify(mockBackupRestoreService).backupChanged(any(), any())
    }

    @Test
    fun `execute should not trigger backup for command without TriggerBackup annotation`() {
        // When
        val exitCode =
            commandExecutor.execute {
                TestCommand { executionOrder.add("regular_command") }
            }

        // Then
        assertThat(exitCode).isEqualTo(0)
        verify(mockBackupRestoreService, never()).backupChanged(any(), any())
    }

    @Test
    fun `execute should not trigger backup when command fails`() {
        // When
        val exitCode =
            commandExecutor.execute {
                FailingBackupTriggeringCommand()
            }

        // Then
        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        verify(mockBackupRestoreService, never()).backupChanged(any(), any())
    }

    @Test
    fun `scheduled commands with TriggerBackup should trigger backup after execution`() {
        // Given
        val state = ClusterState(name = "test", s3Bucket = "test-bucket", target = TestProfiles.awsTarget())
        seedBoundWorkspace(state)
        whenever(mockBackupRestoreService.backupChanged(any(), any()))
            .thenReturn(
                Result.success(
                    IncrementalBackupResult(
                        filesChecked = 1,
                        filesUploaded = 1,
                        filesSkipped = 0,
                        updatedHashes = mapOf("file1" to "hash1"),
                    ),
                ),
            )

        // When
        val parentCommand =
            TestCommand {
                executionOrder.add("parent")
                commandExecutor.schedule {
                    BackupTriggeringCommand { executionOrder.add("scheduled_backup") }
                }
            }
        val exitCode = commandExecutor.executeTopLevel(parentCommand)

        // Then
        assertThat(exitCode).isEqualTo(0)
        verify(mockBackupRestoreService).backupChanged(any(), any())
    }

    // ========== VPC RESTORE ==========

    /**
     * With `EASY_DB_LAB_RESTORE_VPC` set, a target-less top-level command runs with no restore, which
     * reads and writes the target; a targeted command restores first.
     *
     * Control: drop the `@TargetLess` test in `runTopLevel`; the target-less row restores.
     */
    @ParameterizedTest(name = "target-less: {0}")
    @ValueSource(booleans = [true, false])
    fun `a VPC restore runs before a targeted top-level command and never before a target-less one`(targetLess: Boolean) {
        val restores = mutableListOf<String>()
        val recording =
            object : BackupRestoreService by mockBackupRestoreService {
                override fun restoreFromVpc(vpcId: String): Result<VpcRestoreResult> {
                    restores.add(vpcId)
                    return Result.success(VpcRestoreResult(ClusterState(name = "restored"), null))
                }
            }
        getKoin().declare<BackupRestoreService>(recording, allowOverride = true)
        getKoin().declare(ProcessEnvironment(mapOf("EASY_DB_LAB_RESTORE_VPC" to "vpc-1")), allowOverride = true)
        val command = if (targetLess) TargetLessCommand() else TestCommand { }

        val exitCode = commandExecutor.executeTopLevel(command)

        assertThat(exitCode).isZero()
        assertThat(restores).isEqualTo(if (targetLess) emptyList() else listOf("vpc-1"))
    }

    // ========== PROXY STARTUP TESTS ==========

    @Test
    fun `executeTopLevel does not start proxy for a command without RequiresProxy even when infra is UP`() {
        // Given - cluster is fully provisioned, infra UP, Tailscale disabled: every gating
        // condition ensureProxyRunning checks is satisfied. Only the missing annotation should
        // stop the proxy from starting.
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)

        // When - TestCommand carries no @RequiresProxy
        commandExecutor.executeTopLevel(TestCommand { })

        // Then
        verify(mockSocksProxyService, never()).ensureRunning(any())
    }

    @Test
    fun `executeTopLevel starts proxy for a RequiresProxy command when infra is UP and Tailscale is disabled`() {
        // Given
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)

        // When
        commandExecutor.executeTopLevel(ProxyRequiringCommand { })

        // Then
        verify(mockSocksProxyService).ensureRunning(controlHost)
    }

    @Test
    fun `executeTopLevel skips proxy for a RequiresProxy command when Tailscale is enabled`() {
        // Given
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Tailscale,
            )
        seedBoundWorkspace(state)

        // When
        commandExecutor.executeTopLevel(ProxyRequiringCommand { })

        // Then
        verify(mockSocksProxyService, never()).ensureRunning(any())
        // The shell-side tool wrappers learn from the env file that this cluster needs no tunnel.
        assertThat(ProxyEnvFile(context.workingDirectory).read().networkMode).isEqualTo(NetworkMode.Tailscale)
    }

    @Test
    fun `executeTopLevel skips proxy for a RequiresProxy command when no state file exists`() {
        // Given
        whenever(mockClusterStateManager.exists()).thenReturn(false)

        // When
        commandExecutor.executeTopLevel(ProxyRequiringCommand { })

        // Then
        verify(mockSocksProxyService, never()).ensureRunning(any())
    }

    @Test
    fun `executeTopLevel propagates proxy establishment failure and returns non-zero for a RequiresProxy command`() {
        // Given
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)
        whenever(mockSocksProxyService.ensureRunning(controlHost))
            .thenThrow(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        // When - the command body itself must never run once the proxy fails to establish
        val exitCode =
            commandExecutor.executeTopLevel(
                ProxyRequiringCommand { executionOrder.add("should_not_run") },
            )

        // Then - the failure propagates out of the proxy check and is reported like any other
        // command failure, not swallowed into a warning that lets the command proceed
        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(executionOrder).doesNotContain("should_not_run")
    }

    @Test
    fun `executeTopLevel runs a tolerateFailure command's body even when proxy establishment fails`() {
        // Given - RequiresProxy(tolerateFailure = true) is the narrow, explicit opt-in that lets
        // a command survive a proxy failure. Everything else about the failure mode is identical
        // to the non-tolerant case: ensureRunning still throws.
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)
        whenever(mockSocksProxyService.ensureRunning(controlHost))
            .thenThrow(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        // When
        val exitCode =
            commandExecutor.executeTopLevel(
                ToleratingProxyRequiringCommand { executionOrder.add("ran despite proxy failure") },
            )

        // Then - unlike the non-tolerant case, the command body runs and the command succeeds
        assertThat(exitCode).isEqualTo(0)
        assertThat(executionOrder).containsExactly("ran despite proxy failure")
    }

    @Test
    fun `executeTopLevel records the proxy failure so a tolerateFailure command can observe it`() {
        // Given
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)
        whenever(mockSocksProxyService.ensureRunning(controlHost))
            .thenThrow(RuntimeException("port never began accepting connections — see socks5-proxy.log"))
        var observedFailureMessage: String? = null

        // When - the command reads ProxyAvailability itself, from inside its own execute()
        commandExecutor.executeTopLevel(
            ToleratingProxyRequiringCommand {
                observedFailureMessage = proxyAvailability.failure()?.message
            },
        )

        // Then - the command actually observed why the proxy failed, not just that it failed
        assertThat(observedFailureMessage).contains("port never began accepting connections")
    }

    @Test
    fun `executeTopLevel clears a stale proxy failure before the next command runs`() {
        // Given - a tolerant command fails to establish the proxy and records it
        val controlHost =
            ClusterHost(
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )
        val state =
            ClusterState(
                name = "test",
                target = TestProfiles.awsTarget(),
                infrastructureStatus = InfrastructureStatus.UP,
                networkMode = NetworkMode.Socks,
                hosts = mapOf(ServerType.Control to listOf(controlHost)),
            )
        seedBoundWorkspace(state)
        whenever(mockSocksProxyService.ensureRunning(controlHost))
            .thenThrow(RuntimeException("port never began accepting connections — see socks5-proxy.log"))
        commandExecutor.executeTopLevel(ToleratingProxyRequiringCommand { })
        assertThat(proxyAvailability.failure()).isNotNull()

        // When - a later command runs in the same (long-running Server/Repl) process
        commandExecutor.execute { TestCommand { } }

        // Then - the stale failure from the earlier command must not leak into this one
        assertThat(proxyAvailability.failure()).isNull()
    }

    @Test
    fun `Down carries no RequiresProxy so the executor never pre-flights a tunnel it would tear down`() {
        // Down must NOT carry @RequiresProxy. Its teardown path kills the tunnel, so an executor
        // pre-flight would only start a tunnel Down immediately destroys. Down does establish a
        // short-lived tunnel inside its own execute() to flush logs and metrics first
        // (design D3), so this invariant is asserted on the annotation directly rather than on
        // ensureRunning calls, which Down's own backup path now makes.
        //
        // The executor's "no pre-flight without @RequiresProxy" mechanism is covered separately by
        // `executeTopLevel does not start proxy for a command without RequiresProxy even when infra is UP`.
        assertThat(Down::class.java.getAnnotation(RequiresProxy::class.java)).isNull()
    }

    // ========== TEST COMMAND HELPERS ==========

    /** Simple test command that executes a provided action */
    @Command(name = "test-command")
    inner class TestCommand(
        private val action: () -> Unit = {},
    ) : PicoBaseCommand() {
        override fun execute() {
            action()
        }
    }

    /** A [TargetLess] command that does nothing, as `profile setup --name` does in its first run. */
    @TargetLess
    @Command(name = "target-less-command")
    inner class TargetLessCommand : PicoBaseCommand() {
        override fun execute() {
            // Nothing: the executor's restore decision is under test.
        }
    }

    /** A stand-in for `profile setup` that refuses, as a broken `state.local.json` makes it, after reporting why. */
    @TargetLess
    @Command(name = "refusing-setup")
    inner class RefusingSetup : PicoBaseCommand() {
        override fun execute(): Unit = throw CommandFailedException("setup refused")
    }

    /** A stand-in for `profile setup`, which is [TargetLess] like the real one; it throws [SetupRan]. */
    @TargetLess
    @Command(name = "target-less-setup")
    inner class TargetLessSetup : PicoBaseCommand() {
        override fun execute(): Unit = throw SetupRan()
    }

    /** Test command carrying [RequireProfileSetup], otherwise identical to [TestCommand]. */
    @RequireProfileSetup
    @Command(name = "profile-requiring-command")
    inner class ProfileRequiringCommand(
        private val action: () -> Unit = {},
    ) : PicoBaseCommand() {
        override fun execute() {
            action()
        }
    }

    /** A stand-in for `init`: it carries [BindsWorkspace] and [RequireProfileSetup], and does nothing. */
    @BindsWorkspace
    @RequireProfileSetup
    @Command(name = "binding-command")
    inner class BindingCommand : PicoBaseCommand() {
        override fun execute() {
            // The binding is the executor's work.
        }
    }

    /** Test command carrying [RequiresProxy], otherwise identical to [TestCommand]. */
    @RequiresProxy
    @Command(name = "proxy-requiring-command")
    inner class ProxyRequiringCommand(
        private val action: () -> Unit = {},
    ) : PicoBaseCommand() {
        override fun execute() {
            action()
        }
    }

    /**
     * Test command carrying `@RequiresProxy(tolerateFailure = true)` — the narrow opt-in that
     * lets a command survive a proxy establishment failure instead of aborting. Otherwise
     * identical to [TestCommand].
     */
    @RequiresProxy(tolerateFailure = true)
    @Command(name = "tolerating-proxy-requiring-command")
    inner class ToleratingProxyRequiringCommand(
        private val action: () -> Unit = {},
    ) : PicoBaseCommand() {
        override fun execute() {
            action()
        }
    }

    /** Test command that fails with an exception */
    @Command(name = "failing-command")
    inner class FailingCommand : PicoBaseCommand() {
        override fun execute(): Unit = throw RuntimeException("Command failed intentionally")
    }

    /** Test command that dies of a JVM error, which no handler may turn into an exit code */
    @Command(name = "out-of-memory-command")
    inner class OutOfMemoryCommand : PicoBaseCommand() {
        override fun execute(): Unit = throw OutOfMemoryError("heap exhausted")
    }

    /** Test command that fails with the given throwable */
    @Command(name = "throwing-command")
    inner class ThrowingCommand(
        private val failure: Throwable,
    ) : PicoBaseCommand() {
        override fun execute(): Unit = throw failure
    }

    /** Test command that reports its own failure, then signals it through the exit code only */
    @Command(name = "reported-failure-command")
    inner class ReportedFailureCommand : PicoBaseCommand() {
        override fun execute(): Unit = throw CommandFailedException("query failed")
    }

    /** Test command that reads a window of `--since` with `--start`, which the parser refuses. */
    @Command(name = "window-command")
    inner class WindowCommand : PicoBaseCommand() {
        private val window =
            TimeWindowOptions().apply {
                since = "1h"
                start = "-2h"
            }

        override fun execute() {
            readingTime { window.resolve(Clock.systemUTC(), ZoneOffset.UTC) }
        }
    }

    /** Test command with @TriggerBackup annotation */
    @TriggerBackup
    @Command(name = "backup-triggering-command")
    inner class BackupTriggeringCommand(
        private val action: () -> Unit = {},
    ) : PicoBaseCommand() {
        override fun execute() {
            action()
        }
    }

    /** Test command with @TriggerBackup that fails */
    @TriggerBackup
    @Command(name = "failing-backup-command")
    inner class FailingBackupTriggeringCommand : PicoBaseCommand() {
        override fun execute(): Unit = throw RuntimeException("Backup command failed")
    }
}
