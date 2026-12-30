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
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.FixtureDestination
import com.rustyrazorblade.easydblab.configuration.profile.FixtureLocation
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.fixtureDestinationSerializers
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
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

    /** Makes the fixture destination part fail as soon as it starts. */
    private var failPart = false
    private val events = mutableListOf<Event>()
    private lateinit var store: ProfileStore
    private lateinit var prompter: TestPrompter

    /** Each destination part's [DestinationSetup] and the email `profile.yaml` held when the part started. */
    private val parts = mutableListOf<DestinationSetup>()
    private val emailInFileAtStart = mutableListOf<String?>()

    /** The number of questions asked each time a flow's welcome printed. */
    private val questionsAtWelcome = mutableListOf<Int>()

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
        isVm: Boolean = false,
        answers: Map<String, String> = emptyMap(),
    ): Context {
        val koin = getKoin()
        val activeContext = context.copy(activeProfile = active, isInteractive = interactive)
        val plugin =
            FixtureTargetPlugin(serializers = fixtureDestinationSerializers, isVm = isVm) {
                module { factory<ProfileSetupFlow>(named(FixtureTargetPlugin.TYPE)) { recordingFlow() } }
            }
        val registry = TargetPlugins(listOf(plugin))
        val environment = ProcessEnvironment(emptyMap())
        koin.declare(activeContext, allowOverride = true)
        koin.declare(registry)
        koin.declare(environment)
        koin.declare(PreviewDestinations(environment, registry, koin.get()))
        prompter = TestPrompter(answers)
        koin.declare<Prompter>(prompter)
        store = ProfileStore(activeContext.profileDir, registry.serializers, SetupBridgeDoubles.NoEarlierProfile)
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

    /**
     * The fixture destination part: it counts its run, records what it was given and what
     * `profile.yaml` held, asks its one question (the saved endpoint is the default) and saves the
     * profile with the email it was given.
     */
    private fun destinationPart(setup: DestinationSetup) {
        ran++
        check(!failPart) { "the destination part failed" }
        parts += setup
        emailInFileAtStart += runCatching { store.load().email }.getOrNull()
        val endpoint =
            prompter.prompt(
                PART_QUESTION,
                setup.saved
                    ?.paths
                    ?.get(ENDPOINT_PATH)
                    .orEmpty(),
            )
        store.replace(Profile(setup.email, FixtureDestination(FixtureLocation("lab"), endpoint)))
    }

    /** A flow that runs [destinationPart] and records how many questions were asked when its welcome printed. */
    private fun recordingFlow() =
        object : ProfileSetupFlow {
            override fun welcome() {
                questionsAtWelcome += prompter.getCallLog().size
            }

            override fun run(setup: DestinationSetup) = destinationPart(setup)
        }

    private fun saveProfile(
        email: String = "owner@example.com",
        endpoint: String = "saved-endpoint",
    ) = store.replace(Profile(email, FixtureDestination(FixtureLocation("lab"), endpoint)))

    /** What the prompter was asked, with each question's bracketed current value cut off. */
    private val questions: List<String> get() = prompter.getCallLog().map { it.question.substringBefore(" [") }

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
     * A `--name` equal to the startup profile asks for no run when its files can be read: setup runs
     * in this process.
     *
     * Control: drop the `activeResolutionReadable` branch; a restart is requested and nothing runs.
     */
    @Test
    fun `a --name equal to the startup profile sets it up in this run`() {
        activate(ActiveProfile.BUILT_IN)
        saveProfile()

        SetupProfile().apply { name = "default" }.execute()

        assertThat(restart.requested).isNull()
        assertThat(ran).isEqualTo(1)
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

    /**
     * The order of a setup: the email, then the destination part, then (for a VM only) the AxonOps
     * and Tailscale review. A new profile has no `profile.yaml` for the VM step to review, and its
     * values are only asked when missing.
     *
     * Controls: ask the email after the part (rows 1 to 4 list it second); drop the `isVm` test (the
     * non-VM rows ask the review and print its headers); emit `SetupComplete` before the VM step (the
     * VM rows end on another event).
     */
    @ParameterizedTest(name = "isVm {0}, saved email {1}")
    @MethodSource("orders")
    fun `the email comes first, then the part, then the VM settings only for a VM`(
        isVm: Boolean,
        savedEmail: String?,
        expected: List<String>,
        vmEvents: Int,
    ) {
        activate(ActiveProfile.BUILT_IN, isVm = isVm, answers = mapOf("email" to "asked@example.com"))
        savedEmail?.let { saveProfile(email = it) }

        SetupProfile().execute()

        assertThat(questions).containsExactlyElementsOf(expected)
        assertThat(events.filter { it is Event.Setup.TailscaleSetupInstructions || it is Event.Setup.AxonOpsConfigHeader })
            .hasSize(vmEvents)
        assertThat(store.load().email).isEqualTo(if (savedEmail.isNullOrBlank()) "asked@example.com" else savedEmail)
        // "Account setup complete!" closes the run, after the VM step.
        assertThat(events.last()).isEqualTo(Event.Setup.SetupComplete)
    }

    /**
     * A saved profile with no email is asked for it, and `profile.yaml` holds it before the
     * destination part starts, as well as in the part's [DestinationSetup]. A saved email is not asked.
     *
     * Controls: save the email after the part (the file held no email at the part's start); always
     * keep the saved email (the question is not asked and the part gets a blank one).
     */
    @Test
    fun `a saved profile with no email has the answer saved before the destination part runs`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf("email" to "asked@example.com"))
        saveProfile(email = "")

        SetupProfile().execute()

        assertThat(questions).contains(SetupPrompts.EMAIL_QUESTION)
        assertThat(emailInFileAtStart).containsExactly("asked@example.com")
        assertThat(parts.single().email).isEqualTo("asked@example.com")
    }

    /**
     * The email is saved before the destination part, so a part that fails leaves it in the file, and
     * the next run does not ask for it again and hands it to the part.
     *
     * Control: save the email after the part; the file holds none after the failure and the next run asks.
     */
    @Test
    fun `a destination part that fails leaves the saved email and the next run resumes with it`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf("email" to "asked@example.com"))
        saveProfile(email = "")
        failPart = true

        assertThatThrownBy { SetupProfile().execute() }.isInstanceOf(IllegalStateException::class.java)
        assertThat(store.loadForSetup()?.paths?.get(SavedSetup.EMAIL_PATH)).isEqualTo("asked@example.com")

        failPart = false
        prompter.clear()
        SetupProfile().execute()

        assertThat(questions).doesNotContain(SetupPrompts.EMAIL_QUESTION)
        assertThat(parts.single().email).isEqualTo("asked@example.com")
    }

    /**
     * A saved profile with no email takes the full setup, so its welcome prints before the email
     * question. A saved profile with an email shows no welcome.
     *
     * Control: print the welcome after the email; the welcome sees one question asked.
     */
    @Test
    fun `a saved profile with no email shows the welcome before the email question`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf("email" to "asked@example.com"))
        saveProfile(email = "")

        SetupProfile().execute()

        assertThat(questionsAtWelcome).containsExactly(0)
    }

    /** Control: show the welcome for every saved profile; the list is not empty. */
    @Test
    fun `a saved profile with an email shows no welcome`() {
        activate(ActiveProfile.BUILT_IN)
        saveProfile(email = "owner@example.com")

        SetupProfile().execute()

        assertThat(questionsAtWelcome).isEmpty()
    }

    /** Control: ask the email whenever the profile is saved; the saved email is asked for and replaced. */
    @Test
    fun `a saved email is kept and not asked`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf("email" to "asked@example.com"))
        saveProfile(email = "owner@example.com")

        SetupProfile().execute()

        assertThat(questions).doesNotContain(SetupPrompts.EMAIL_QUESTION)
        assertThat(parts.single().email).isEqualTo("owner@example.com")
        assertThat(emailInFileAtStart).containsExactly("owner@example.com")
    }

    /**
     * A saved profile with no email and a value setup repairs cannot be updated yet. The email is not
     * lost: the destination part's first save writes the email it was given.
     *
     * Control: rethrow every failure of the early save; setup fails before the part runs.
     */
    @Test
    fun `an email that cannot be saved early is written by the destination part's first save`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf("email" to "asked@example.com"))
        saveProfile(email = "")
        val unreadable =
            store.file.readLines().joinToString("\n", postfix = "\n") { line ->
                if (line.trimStart().startsWith("endpoint:")) line.substringBefore("endpoint:") + "endpoint: [1, 2]" else line
            }
        store.file.writeText(unreadable)

        SetupProfile().execute()

        assertThat(parts.single().email).isEqualTo("asked@example.com")
        assertThat(store.load().email).isEqualTo("asked@example.com")
    }

    /**
     * A failure of the early email save that setup does not repair (the file changed under the
     * command and no longer parses) is the user's to fix: it is rethrown and the part does not run.
     *
     * Control: swallow every remedy; setup goes on and the part runs.
     */
    @Test
    fun `an email save that fails for a reason setup does not repair is rethrown`() {
        activate(ActiveProfile.BUILT_IN)
        saveProfile(email = "")
        val corrupting =
            object : Prompter {
                override fun prompt(
                    question: String,
                    default: String,
                    secret: Boolean,
                ): String {
                    store.file.writeText("email: [")
                    return "asked@example.com"
                }
            }
        getKoin().declare<Prompter>(corrupting)

        assertThatThrownBy { SetupProfile().execute() }.isInstanceOf(ProfileFileException::class.java)
        assertThat(ran).isZero()
    }

    /**
     * The REPL keeps the clients of the profile it started with, so `--overwrite` there is refused
     * before it asks anything or changes anything.
     *
     * Control: drop the `isInteractive` test; the confirmation is asked and the profile changes.
     */
    @Test
    fun `--overwrite in the REPL is refused and changes nothing`() {
        activate(ActiveProfile.BUILT_IN, interactive = true, answers = mapOf(START_AGAIN to "yes"))
        saveProfile()
        val before = store.file.readBytes()

        assertThatThrownBy { SetupProfile().apply { overwrite = true }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("Leave the REPL and run easy-db-lab profile setup --overwrite.")

        assertThat(events).containsExactly(Event.Setup.SetupOverwriteInRepl("default"))
        assertThat(questions).isEmpty()
        assertThat(store.file.readBytes()).isEqualTo(before)
        assertThat(ran).isZero()
    }

    /**
     * `--overwrite` answered no changes nothing and runs no part.
     *
     * Control: skip the confirmation; the part runs and replaces `profile.yaml`.
     */
    @Test
    fun `--overwrite answered no leaves the profile as it was`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf(START_AGAIN to "no"))
        saveProfile()
        val before = store.file.readBytes()

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(questions).containsExactly("Start profile default (Fixture) again? (yes/no)")
        assertThat(stdout.toString()).contains("Profile default not changed.")
        assertThat(store.file.readBytes()).isEqualTo(before)
        assertThat(ran).isZero()
    }

    /**
     * A profile an earlier release saved names no destination; the confirmation says so.
     *
     * Control: name another fallback in the question; the asked question differs.
     */
    @Test
    fun `--overwrite on a profile that names no destination asks about no destination`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf(START_AGAIN to "no"))
        store.legacyFile.parentFile.mkdirs()
        store.legacyFile.writeText("email: \"owner@example.com\"\n")

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(questions).containsExactly("Start profile default (no destination) again? (yes/no)")
        assertThat(ran).isZero()
    }

    /**
     * The short answers count: `y` starts again and runs the part, `n` changes nothing.
     *
     * Control: drop `"y"` from the accepted answers; the `y` row is refused and asked again.
     */
    @ParameterizedTest(name = "answer {0} runs the part: {1}")
    @CsvSource("y, 1", "n, 0")
    fun `--overwrite accepts the short answers`(
        answer: String,
        runs: Int,
    ) {
        activate(ActiveProfile.BUILT_IN, answers = mapOf(START_AGAIN to answer, PART_QUESTION to "new-endpoint"))
        saveProfile()

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(prompter.getCallLog().count { it.question.endsWith("again? (yes/no)") }).isEqualTo(1)
        assertThat(ran).isEqualTo(runs)
    }

    /**
     * An answer that is neither yes nor no is refused and asked again; the next `n` changes nothing.
     *
     * Control: accept any answer as yes; the part runs and `profile.yaml` is replaced.
     */
    @Test
    fun `--overwrite asks again after an answer that is neither yes nor no`() {
        activate(ActiveProfile.BUILT_IN)
        prompter.addSequentialResponses(START_AGAIN, "maybe", "n")
        saveProfile()
        val before = store.file.readBytes()

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(prompter.getCallLog().count { it.question.endsWith("again? (yes/no)") }).isEqualTo(2)
        assertThat(ran).isZero()
        assertThat(store.file.readBytes()).isEqualTo(before)
    }

    /**
     * `--overwrite` answered yes runs the full setup with nothing prefilled: no question shows a
     * saved default, `profile.yaml` is replaced, a file beside it stays, and the `down` warning came
     * first.
     *
     * The part receives the replaced profile's values, so it can keep what the owner decided to keep.
     *
     * Control: pass the saved setup to the part; its question shows the saved endpoint as its default.
     * Control: pass no replaced setup; the replaced values assertion fails.
     */
    @Test
    fun `--overwrite answered yes starts again with no saved default and keeps the other profile files`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf(START_AGAIN to "yes", PART_QUESTION to "new-endpoint"))
        saveProfile()
        val kept = File(store.file.parentFile, "cassandra_versions/mine.yaml").apply { parentFile.mkdirs() }
        kept.writeText("keep")

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(prompter.getCallLog().filter { it.question == PART_QUESTION }.map { it.default }).containsExactly("")
        assertThat(parts.single().saved).isNull()
        assertThat(
            parts
                .single()
                .replaced
                ?.paths
                ?.get(ENDPOINT_PATH),
        ).isEqualTo("saved-endpoint")
        assertThat((store.load().destination as FixtureDestination).endpoint).isEqualTo("new-endpoint")
        assertThat(kept).hasContent("keep")
        assertThat(stdout.toString()).contains("makes every command, `down` included, refuse to run in a workspace bound to it")
    }

    /**
     * `--overwrite` answered yes on a VM target asks the AxonOps and Tailscale settings, with blank
     * defaults, so the settings the replaced file held are not dropped without a question.
     *
     * Control: take the new-profile form after `--overwrite`; no AxonOps or Tailscale question is asked.
     */
    @Test
    fun `--overwrite answered yes on a VM target asks the VM settings`() {
        activate(ActiveProfile.BUILT_IN, isVm = true, answers = mapOf(START_AGAIN to "yes"))
        saveProfile()

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(questions.takeLast(VM_REVIEW.size)).containsExactlyElementsOf(VM_REVIEW)
    }

    /**
     * With no saved profile `--overwrite` is a plain setup: no confirmation.
     *
     * Control: ask the confirmation whatever the profile; the question appears.
     */
    @Test
    fun `--overwrite with no saved profile is a plain setup`() {
        activate(ActiveProfile.BUILT_IN)

        SetupProfile().apply { overwrite = true }.execute()

        assertThat(questions).doesNotContain("Start profile default (Fixture) again? (yes/no)")
        assertThat(ran).isEqualTo(1)
    }

    /**
     * `--overwrite --name`: the first run only records the restart request. The restarted run, which
     * parses the same arguments, asks the confirmation and replaces the named profile.
     *
     * Control: ignore `--overwrite` in the restarted run; the saved endpoint is prefilled and no
     * confirmation is asked.
     */
    @Test
    fun `--overwrite with --name asks in the restarted run and not in the first`() {
        activate(ActiveProfile.BUILT_IN, answers = mapOf(START_AGAIN to "yes", PART_QUESTION to "new-endpoint"))
        SetupProfile()
            .apply {
                name = "lab"
                overwrite = true
            }.execute()
        assertThat(restart.requested).isEqualTo(ActiveProfile("lab", ProfileSource.COMMAND_OPTION))
        assertThat(questions).isEmpty()
        assertThat(ran).isZero()

        activate(ActiveProfile("lab", ProfileSource.COMMAND_OPTION), answers = mapOf(START_AGAIN to "yes", PART_QUESTION to "new-endpoint"))
        saveProfile()
        SetupProfile()
            .apply {
                name = "lab"
                overwrite = true
            }.execute()

        assertThat(questions).containsExactly("Start profile lab (Fixture) again? (yes/no)", SetupPrompts.EMAIL_QUESTION, PART_QUESTION)
        assertThat((store.load().destination as FixtureDestination).endpoint).isEqualTo("new-endpoint")
    }

    private companion object {
        const val PART_QUESTION = "Fixture question?"
        const val START_AGAIN = "again?"
        const val ENDPOINT_PATH = "destination.endpoint"
        val VM_REVIEW =
            listOf("AxonOps Org?", "AxonOps Key?", "Tailscale OAuth Client ID?", "Tailscale OAuth Client Secret?")

        @JvmStatic
        fun orders(): List<Arguments> =
            listOf(
                Arguments.of(true, null, listOf(SetupPrompts.EMAIL_QUESTION, PART_QUESTION), 1),
                Arguments.of(false, null, listOf(SetupPrompts.EMAIL_QUESTION, PART_QUESTION), 0),
                Arguments.of(true, "", listOf(SetupPrompts.EMAIL_QUESTION, PART_QUESTION) + VM_REVIEW, 1),
                Arguments.of(false, "", listOf(SetupPrompts.EMAIL_QUESTION, PART_QUESTION), 0),
                Arguments.of(true, "owner@example.com", listOf(PART_QUESTION) + VM_REVIEW, 1),
                Arguments.of(false, "owner@example.com", listOf(PART_QUESTION), 0),
            )
    }
}
