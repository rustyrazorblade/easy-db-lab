package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileName
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * Guards what `profile setup` does with the active profile: the hint to make it the default, the
 * `--name` that asks for one more run or is refused, and the profile files that cannot be read.
 *
 * Every case runs the real picker over one fixture destination whose flow only records that it ran,
 * so a refusal shows as a flow that never ran.
 *
 * Strategy: the hint is a table of active profile by account default; the restart request is a
 * table of name by `default-profile` state; each refusal rule is a case with the case that must
 * still run beside it. The restart request is the real [ProfileRestartRequest] of the graph.
 */
class SetupProfileTest : BaseKoinTest() {
    private val output = BufferedOutputHandler()
    private val stdout = ByteArrayOutputStream()
    private val originalOut = System.out
    private var ran = 0
    private val events = mutableListOf<Event>()

    override fun additionalTestModules(): List<Module> = listOf(module { single<OutputHandler> { output } })

    @BeforeEach
    fun captureStdout() {
        System.setOut(PrintStream(stdout))
    }

    @AfterEach
    fun restoreStdout() {
        System.setOut(originalOut)
    }

    /** Declares the context with [active], a fixture destination, and an empty store for the profile. */
    private fun activate(
        active: ActiveProfile,
        interactive: Boolean = false,
    ): Context {
        val koin = getKoin()
        val activeContext = context.copy(activeProfile = active, isInteractive = interactive)
        val plugin =
            FixtureTargetPlugin {
                module { factory<ProfileSetupFlow>(named(FixtureTargetPlugin.TYPE)) { ProfileSetupFlow { ran++ } } }
            }
        val registry = TargetPlugins(listOf(plugin))
        val environment = ProcessEnvironment(emptyMap())
        koin.declare(activeContext, allowOverride = true)
        koin.declare(registry)
        koin.declare(environment)
        koin.declare(PreviewDestinations(environment, registry, koin.get()))
        koin.declare<Prompter>(TestPrompter(emptyMap()))
        val store = ProfileStore(activeContext.profileDir, registry.serializers, SetupBridgeDoubles.NoEarlierProfile)
        store.file.delete()
        store.legacyFile.delete()
        koin.declare(store)
        koin.get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events.add(envelope.event)
                }

                override fun close() = Unit
            },
        )
        return activeContext
    }

    private val restart: ProfileRestartRequest get() = getKoin().get()

    private val accountDefault: AccountDefaultProfile get() = AccountDefaultProfile(context.easyDbLabUserDirectory)

    private fun breakAccountDefault() = accountDefault.file.writeText("../x\n")

    private fun hint(name: String) = "Run 'easy-db-lab profile use --global $name' to make it the default."

    /**
     * The hint prints only when the profile set up is not the account default, which is `default`
     * when no file names one.
     *
     * Control: always print the hint; the rows that expect none fail.
     */
    @ParameterizedTest(name = "active {0}, account default {1}: hint {2}")
    @CsvSource(
        "lab,     ,     true",
        "lab,     lab,  false",
        "lab,     ops,  true",
        "default, ,     false",
        "default, lab,  true",
    )
    fun `the hint prints when the profile is not the account default`(
        active: String,
        storedDefault: String?,
        printed: Boolean,
    ) {
        storedDefault?.let { accountDefault.write(it) }
        val source = if (active == Constants.ConfigPaths.BUILT_IN_PROFILE) ProfileSource.BUILT_IN else ProfileSource.ENVIRONMENT
        activate(ActiveProfile(active, source))

        SetupProfile().execute()

        assertThat(ran).isEqualTo(1)
        if (printed) {
            assertThat(stdout.toString()).contains(hint(active))
        } else {
            assertThat(stdout.toString()).doesNotContain("profile use")
        }
    }

    /**
     * Outside the REPL, a `--name` that is not yet the active profile asks for one more run over it
     * and does nothing else: no flow, no hint and no refusal, even when `default-profile` cannot be
     * read and the name is the built-in one.
     *
     * Controls: delete the branch (the `lab` rows refuse with `SetupNameNotActive`); test the name
     * against the active profile instead of its source (the `default` row reaches the file check,
     * which refuses).
     */
    @ParameterizedTest(name = "--name {0}, default-profile broken: {1}")
    @CsvSource("lab, false", "lab, true", "default, true")
    fun `outside the REPL a --name asks for one more run over it and sets nothing up`(
        name: String,
        broken: Boolean,
    ) {
        if (broken) breakAccountDefault()
        activate(ActiveProfile.BUILT_IN)

        SetupProfile().apply { this.name = name }.execute()

        assertThat(restart.requested).isEqualTo(ActiveProfile(name, ProfileSource.COMMAND_OPTION))
        assertThat(ran).isZero()
        assertThat(stdout.toString()).doesNotContain("profile use")
        assertThat(output.errors).isEmpty()
    }

    /**
     * A `--name` that breaks the rule fails with one event naming the rule, and asks for no run, in
     * the CLI and in the REPL.
     *
     * Controls: throw without the emit (no event); build the [ActiveProfile] with no check (an
     * `IllegalArgumentException`, no event); test `isInteractive` before the rule (the REPL row gets
     * `SetupNameNotActive`); drop `isError()` from `SetupNameInvalid` (no error line).
     */
    @ParameterizedTest(name = "interactive: {0}")
    @ValueSource(booleans = [false, true])
    fun `an invalid --name is refused with one event naming the rule`(interactive: Boolean) {
        activate(ActiveProfile.BUILT_IN, interactive = interactive)

        assertThatThrownBy { SetupProfile().apply { name = "a b" }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(ProfileName.RULE)
        assertThat(events).containsExactly(Event.Setup.SetupNameInvalid("a b"))
        assertThat(events.single().toDisplayString())
            .startsWith("--name 'a b' is not a valid profile name")
            .contains(ProfileName.RULE)
        assertThat(output.errors.map { it.first }).containsExactly(events.single().toDisplayString())
        assertThat(restart.requested).isNull()
        assertThat(ran).isZero()
    }

    /**
     * The REPL keeps its profile, so a `--name` that is not it is refused and asks for no run.
     *
     * Controls: drop the `isInteractive` test (a request is made and nothing is refused); drop
     * `isError()` from `SetupNameNotActive` (no error line).
     */
    @Test
    fun `in the REPL a --name that is not the active profile is refused`() {
        activate(ActiveProfile.BUILT_IN, interactive = true)

        assertThatThrownBy { SetupProfile().apply { name = "lab" }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessage(
                "This REPL uses the profile 'default' until it restarts. Leave the REPL and run " +
                    "easy-db-lab profile setup --name 'lab'.",
            )
        assertThat(events).containsExactly(Event.Setup.SetupNameNotActive("lab", "default"))
        assertThat(output.errors.map { it.first }).containsExactly(events.single().toDisplayString())
        assertThat(restart.requested).isNull()
        assertThat(ran).isZero()
    }

    /** Control: never check the files; the flow runs and sets up `default`. */
    @Test
    fun `a bad default-profile fails setup without --name`() {
        breakAccountDefault()
        activate(ActiveProfile.BUILT_IN)

        assertThatThrownBy { SetupProfile().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(accountDefault.file.absolutePath)
            .hasMessageContaining("profile use --global <name>")
        assertThat(ran).isZero()
        assertThat(output.errors.map { it.first }).anySatisfy { assertThat(it).contains(accountDefault.file.absolutePath) }
    }

    /**
     * A bad `state.local.json` refuses setup only when no earlier source named the profile: the
     * variable outranks the binding, and the built-in name is what the binding would have replaced.
     *
     * Controls: fail on every unreadable file (the variable row fails); drop the binding check from
     * `requireResolvableName` (the built-in row runs the flow and fails).
     */
    @ParameterizedTest(name = "active profile from {0}")
    @ValueSource(strings = ["ENVIRONMENT", "BUILT_IN"])
    fun `a bad state local json fails setup only when no earlier source named the profile`(source: String) {
        val active =
            activate(if (source == "BUILT_IN") ActiveProfile.BUILT_IN else ActiveProfile("lab", ProfileSource.ENVIRONMENT))
        File(active.workingDirectory, Constants.Workspace.LOCAL_STATE_FILE).writeText("{ not json")

        if (source == "BUILT_IN") {
            assertThatThrownBy { SetupProfile().execute() }
                .isInstanceOf(CommandFailedException::class.java)
                .hasMessageContaining("${Constants.Workspace.LOCAL_STATE_FILE} cannot be read")
            assertThat(ran).isZero()
        } else {
            SetupProfile().execute()
            assertThat(ran).isEqualTo(1)
        }
    }

    /**
     * The second run, whose active profile `--name` named: setup runs and asks for no further run. A
     * bad `default-profile` does not stop it, and the hint always prints, because only `profile use`
     * repairs the file the next workspace command refuses; `default` too.
     *
     * Control: count the command option as a later source than the files; the bad file then fails
     * setup. Control: read the bad file as `default`; the `default` row prints no hint. Control: drop
     * the source test from the restart branch; a request is made and the flow does not run.
     */
    @ParameterizedTest
    @ValueSource(strings = ["lab", "default"])
    fun `profile setup --name with a bad default-profile runs the flow and prints the hint`(name: String) {
        breakAccountDefault()
        activate(ActiveProfile(name, ProfileSource.COMMAND_OPTION))

        SetupProfile().apply { this.name = name }.execute()

        assertThat(ran).isEqualTo(1)
        assertThat(restart.requested).isNull()
        assertThat(stdout.toString()).contains(hint(name))
    }
}
