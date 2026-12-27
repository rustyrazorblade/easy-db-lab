package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.aws.AwsTargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.FixtureDestination
import com.rustyrazorblade.easydblab.configuration.profile.FixtureLocation
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.fixtureDestinationSerializers
import com.rustyrazorblade.easydblab.di.awsSetupFlowModule
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.ConsolePrompter
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose

/**
 * The destination picker over fixture plugins: which Koin application each flow comes from, what the
 * picker asks, and what the setup application leaves in the root.
 *
 * Each fixture plugin's setup module binds an [OnlySetup] object and a flow under its type that
 * resolves it and records the run in [ran]. The test root's registry, gate, prompter and profile
 * store are declared per test, before the command resolves them.
 */
class SetupPluginLoadTest : BaseKoinTest() {
    private val ran = mutableListOf<Pair<String, SavedSetup?>>()
    private val output = BufferedOutputHandler()

    /** Only a setup module binds it, so the root resolving one means a setup module leaked into it. */
    class OnlySetup(
        val type: String,
    )

    /** A setup-module object that records its close. */
    class Closing {
        var closed: Boolean = false
    }

    override fun additionalTestModules(): List<Module> = listOf(module { single<OutputHandler> { output } })

    @BeforeEach
    fun noProfile() {
        val store = getKoin().get<ProfileStore>()
        store.file.delete()
        store.legacyFile.delete()
    }

    /** A fixture plugin of [type] whose setup module binds its [OnlySetup], its recording flow and [extra]. */
    private fun plugin(
        type: String,
        complete: Boolean = true,
        serializers: SerializersModule = EmptySerializersModule(),
        extra: Module.() -> Unit = {},
    ): TargetPlugin =
        FixtureTargetPlugin(type, serializers, displayName = type.uppercase(), complete = complete, isVm = false) {
            module {
                single { OnlySetup(type) }
                factory<ProfileSetupFlow>(named(type)) {
                    val only = get<OnlySetup>()
                    ProfileSetupFlow { setup -> ran += only.type to setup.saved }
                }
                extra()
            }
        }

    /** The `fix` plugin, the one that registers [FixtureDestination]. */
    private fun fix(
        complete: Boolean = true,
        extra: Module.() -> Unit = {},
    ): TargetPlugin = plugin(FixtureDestination.TYPE, complete, fixtureDestinationSerializers, extra)

    /** Declares [plugins] as the root registry, [gate] as the preview variable, [answers] as the prompter, and a store over the registry. */
    private fun root(
        vararg plugins: TargetPlugin,
        gate: String? = null,
        answers: Map<String, String> = emptyMap(),
    ): TestPrompter {
        val registry = TargetPlugins(plugins.toList())
        val environment = ProcessEnvironment(listOfNotNull(gate?.let { Constants.Environment.PREVIEW_DESTINATIONS to it }).toMap())
        val prompter = TestPrompter(answers)
        val koin = getKoin()
        koin.declare(registry)
        koin.declare(environment)
        koin.declare(PreviewDestinations(environment, registry, koin.get()))
        koin.declare<Prompter>(prompter)
        koin.declare(ProfileStore(koin.get<Context>().profileDir, registry.serializers, SetupBridgeDoubles.NoEarlierProfile))
        return prompter
    }

    private val store: ProfileStore get() = getKoin().get()

    private val destinationLines: List<String>
        get() = output.messages.filter { it.startsWith("Destination: ") }

    /** Control: build the setup module into the root; the root then resolves [OnlySetup]. */
    @Test
    fun `a picked fixture's flow comes from its own setup application and the root never sees its objects`() {
        root(plugin("a"), fix(), answers = mapOf("Which destination?" to "fix"))

        SetupProfile().execute()

        assertThat(ran).containsExactly("fix" to null)
        assertThat(getKoin().getOrNull<OnlySetup>()).isNull()
    }

    /** Control: drop the root branch of the lookup; no flow is found for `aws`. */
    @Test
    fun `the AWS flow comes from the root through the lookup`() {
        root(AwsTargetPlugin())
        getKoin().loadModules(
            listOf(
                module {
                    factory<ProfileSetupFlow>(named(AwsDestination.TYPE)) {
                        ProfileSetupFlow {
                            ran += "root-aws" to it.saved
                            // The real destination part saves the profile; the shared VM step updates it.
                            store.replace(TestProfiles.profile())
                        }
                    }
                },
            ),
        )

        SetupProfile().execute()

        assertThat(ran).containsExactly("root-aws" to null)
    }

    @Test
    fun `a destination with no flow bound anywhere fails setup naming it`() {
        root(AwsTargetPlugin())
        getKoin().unloadModules(listOf(awsSetupFlowModule))

        assertThatThrownBy { SetupProfile().execute() }
            .isInstanceOf(CommandFailedException::class.java)
        assertThat(output.errors.map { it.first })
            .containsExactly(Event.Setup.SetupFlowUnavailable("AWS", "No setup flow is bound for destination 'aws'.").toDisplayString())
    }

    /**
     * A flow that asks for a hidden value in a process with no terminal fails setup with a typed
     * refusal that names the profile, the prompt and how to run setup in a terminal, never a raw
     * console error.
     *
     * Control: let the no-terminal failure out of `profile setup`; it is not a CommandFailedException
     * and no refusal is emitted.
     */
    @Test
    fun `a hidden prompt with no terminal fails setup with a typed refusal`() {
        val noTerminal = ConsolePrompter(secretReader = { null })
        root(
            FixtureTargetPlugin("b", EmptySerializersModule(), displayName = "B", isVm = false) {
                module {
                    factory<ProfileSetupFlow>(named("b")) {
                        ProfileSetupFlow { noTerminal.prompt("Secret key", "", secret = true) }
                    }
                }
            },
        )

        val expected = Event.Setup.InteractiveTerminalRequired(getKoin().get<Context>().profile, "Secret key").toDisplayString()
        assertThatThrownBy { SetupProfile().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessage(expected)
        assertThat(output.errors.map { it.first }).containsExactly(expected)
    }

    /** Control: return the first flow found; the fixture's flow runs. */
    @Test
    fun `a flow bound in both the setup module and the root fails setup`() {
        root(fix())
        getKoin().loadModules(
            listOf(
                module {
                    factory<ProfileSetupFlow>(named(FixtureDestination.TYPE)) {
                        ProfileSetupFlow {
                            ran +=
                                "root-fix" to it.saved
                        }
                    }
                },
            ),
        )

        assertThatThrownBy { SetupProfile().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessage(Event.Setup.SetupFlowUnavailable("FIX", "Two setup flows are bound for destination 'fix'.").toDisplayString())
        assertThat(ran).isEmpty()
    }

    /** Control: leave out `app.close()`; the closing object is never closed. */
    @Test
    fun `a flow that throws closes its setup application and a second setup runs it again`() {
        val closings = mutableListOf<Closing>()
        val failure = IllegalStateException("the b flow failed")
        val b =
            FixtureTargetPlugin("b", EmptySerializersModule(), displayName = "B", isVm = false) {
                module {
                    single { Closing().also { closings += it } } onClose { it?.closed = true }
                    factory<ProfileSetupFlow>(named("b")) {
                        get<Closing>()
                        ProfileSetupFlow { throw failure }
                    }
                }
            }
        root(b)

        assertThatThrownBy { SetupProfile().execute() }.isSameAs(failure)
        assertThatThrownBy { SetupProfile().execute() }.isSameAs(failure)

        assertThat(closings).hasSize(2)
        assertThat(closings).allSatisfy { assertThat(it.closed).isTrue() }
    }

    /** Control: always prompt; the prompter logs the destination question. */
    @Test
    fun `with one destination enabled setup states it and asks nothing`() {
        val prompter = root(fix(), plugin("p", complete = false))

        SetupProfile().execute()

        // The destination is not asked; the shared part's email question is the only one.
        assertThat(prompter.getCallLog().map { it.question }).containsExactly(SetupPrompts.EMAIL_QUESTION)
        assertThat(destinationLines).containsExactly(Event.Setup.DestinationSelected("FIX").toDisplayString())
        assertThat(ran).containsExactly("fix" to null)
    }

    @Test
    fun `a blank answer picks the first complete destination`() {
        val prompter = root(plugin("p", complete = false), plugin("a"), fix(), gate = "p", answers = mapOf("Which destination?" to ""))

        SetupProfile().execute()

        assertThat(prompter.getCallLog().map { it.question })
            .containsExactly("Which destination? (p = P (preview), a = A, fix = FIX)", SetupPrompts.EMAIL_QUESTION)
        assertThat(ran).containsExactly("a" to null)
        assertThat(destinationLines).containsExactly(Event.Setup.DestinationSelected("A").toDisplayString())
    }

    /** Control: return the registry's first plugin when none is enabled; the `p` flow runs. */
    @Test
    fun `with every destination a preview the gate does not name setup fails naming them and saves nothing`() {
        val prompter = root(plugin("p", complete = false), fix(complete = false))

        assertThatThrownBy { SetupProfile().execute() }.isInstanceOf(CommandFailedException::class.java)

        val refusal = Event.Setup.NoDestinationEnabled(Constants.Environment.PREVIEW_DESTINATIONS, listOf("p", "fix"))
        assertThat(output.errors.map { it.first }).containsExactly(refusal.toDisplayString())
        assertThat(prompter.getCallLog()).isEmpty()
        assertThat(ran).isEmpty()
        assertThat(store.file).doesNotExist()
    }

    /** Control: remove the try limit; the fourth answer picks `fix` and its flow runs. */
    @Test
    fun `three unknown answers fail setup and save nothing`() {
        val prompter = root(plugin("a"), fix())
        prompter.addSequentialResponses("Which destination?", "gcp", "gcp", "gcp", "fix")

        assertThatThrownBy { SetupProfile().execute() }.isInstanceOf(CommandFailedException::class.java)

        assertThat(prompter.getCallLog()).hasSize(3)
        assertThat(ran).isEmpty()
        assertThat(store.file).doesNotExist()
        assertThat(destinationLines).isEmpty()
    }

    /** Control: read `enabled()` in the review; the unknown gate entry fails it. */
    @Test
    fun `a saved profile is reviewed by its own flow whatever the gate says`() {
        val prompter = root(plugin("a"), fix(complete = false), gate = "bogus")
        store.replace(Profile(email = "user@test.com", destination = FixtureDestination(FixtureLocation("lab"))))

        SetupProfile().execute()

        val (type, saved) = ran.single()
        assertThat(type).isEqualTo("fix")
        assertThat(saved?.type).isEqualTo("fix")
        assertThat(saved?.paths).containsEntry("destination.location.place", "lab")
        assertThat(prompter.getCallLog()).isEmpty()
        assertThat(destinationLines).isEmpty()
    }

    /**
     * Control: load the setup module into the root with overrides off and unload it in `finally`;
     * the root's [Prompter] binding is gone afterwards.
     */
    @Test
    fun `a setup module that binds a bridged type fails setup and leaves the root as it was`() {
        val c =
            FixtureTargetPlugin("c", EmptySerializersModule(), displayName = "C", isVm = false) {
                module {
                    single { OnlySetup("c") }
                    single<Prompter> { TestPrompter() }
                }
            }
        val prompter = root(c)

        assertThatThrownBy { SetupProfile().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("The C setup module")
            .hasMessageContaining(Prompter::class.qualifiedName)

        assertThat(getKoin().get<Prompter>()).isSameAs(prompter)
        assertThat(getKoin().getOrNull<OnlySetup>()).isNull()
    }
}
