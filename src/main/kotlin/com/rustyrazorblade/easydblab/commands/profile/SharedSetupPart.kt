package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.profile.AxonOps
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileRemedy
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.Tailscale
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.PromptField
import com.rustyrazorblade.easydblab.output.SetupPrompts

/**
 * The questions profile setup asks for every destination, so no destination part asks them: the
 * owner's email, and the AxonOps and Tailscale settings of a target that is a VM.
 *
 * It exists so that each destination part is only its own questions. [SetupProfile] runs the email
 * before the destination part and the VM settings after it, in the order the `setup` spec states.
 * Each step saves what it collected through [ProfileStore.update], so a later failure keeps it.
 */
class SharedSetupPart(
    private val prompts: SetupPrompts,
    private val profileStore: ProfileStore,
    private val eventBus: EventBus,
) {
    /**
     * The owner's email: the saved one, or the answer when the profile holds none. A saved profile
     * with no email has the answer saved at once, before the destination part runs, so a part that
     * reads `profile.yaml` finds it. A new profile has no `profile.yaml` yet (its destination is
     * required), so its email is only returned; the destination part's first save writes it.
     */
    fun email(saved: SavedSetup?): String {
        val held = saved?.paths?.get(SavedSetup.EMAIL_PATH).orEmpty()
        // The question's info line prints only when the question is asked.
        val email = held.ifBlank { prompts.email(null) }
        if (saved != null && email != held) saveEmail(email)
        return email
    }

    /**
     * Asks the AxonOps and Tailscale settings of a VM target and saves them. A new profile ([saved]
     * null) asks the missing ones; a saved profile reviews each one with the saved value as its
     * default. A profile that [startedAgain] (`--overwrite`) is reviewed too, with blank defaults, so
     * the settings its replaced file held are asked for and not dropped without a question.
     */
    fun vmSettings(
        saved: SavedSetup?,
        startedAgain: Boolean = false,
    ) {
        val held = { path: String -> saved?.paths?.get(path).orEmpty() }
        val reviewing = saved != null || startedAgain
        val settings = if (reviewing) review(held) else askNew(held)
        profileStore.update { profile ->
            profile.copy(
                axonOps = AxonOps.orNull(settings.axonOpsOrg, settings.axonOpsKey),
                tailscale =
                    Tailscale.orNull(
                        settings.tailscaleClientId,
                        settings.tailscaleClientSecret,
                        profile.tailscale?.tag ?: Constants.Tailscale.DEFAULT_DEVICE_TAG,
                    ),
            )
        }
        eventBus.emit(if (reviewing) Event.Setup.ConfigurationUpdated else Event.Setup.ConfigurationSaved)
    }

    private fun askNew(held: (String) -> String): VmSettings {
        val axonOpsOrg =
            prompts.promptIfMissing(
                held(SavedSetup.AXONOPS_ORG_PATH).orNull(),
                PromptField("AxonOps Org", "", skippable = true),
            )
        val axonOpsKey =
            prompts.promptIfMissing(
                held(SavedSetup.AXONOPS_KEY_PATH).orNull(),
                PromptField("AxonOps Key", "", secret = true, skippable = true),
            )
        eventBus.emit(Event.Setup.TailscaleSetupInstructions(Constants.Tailscale.DEFAULT_DEVICE_TAG))
        val clientId =
            prompts.promptIfMissing(
                held(SavedSetup.TAILSCALE_CLIENT_ID_PATH).orNull(),
                PromptField("Tailscale OAuth Client ID", "", skippable = true),
            )
        val clientSecret =
            prompts.promptIfMissing(
                held(SavedSetup.TAILSCALE_CLIENT_SECRET_PATH).orNull(),
                PromptField("Tailscale OAuth Client Secret", "", secret = true, skippable = true),
            )
        return VmSettings(axonOpsOrg, axonOpsKey, clientId, clientSecret)
    }

    private fun review(held: (String) -> String): VmSettings {
        eventBus.emit(Event.Setup.AxonOpsConfigHeader)
        val axonOpsOrg = prompts.promptForUpdate("AxonOps Org", held(SavedSetup.AXONOPS_ORG_PATH))
        val axonOpsKey = prompts.promptForUpdate("AxonOps Key", held(SavedSetup.AXONOPS_KEY_PATH), secret = true)
        eventBus.emit(Event.Setup.TailscaleConfigHeader(Constants.Tailscale.DEFAULT_DEVICE_TAG))
        val clientId = prompts.promptForUpdate("Tailscale OAuth Client ID", held(SavedSetup.TAILSCALE_CLIENT_ID_PATH))
        val clientSecret =
            prompts.promptForUpdate("Tailscale OAuth Client Secret", held(SavedSetup.TAILSCALE_CLIENT_SECRET_PATH), secret = true)
        return VmSettings(axonOpsOrg, axonOpsKey, clientId, clientSecret)
    }

    /**
     * Saves [email] into the saved profile. A saved profile that cannot be read yet (an earlier
     * `settings.yaml` with no credentials, or a value setup repairs) is left to the destination part,
     * whose first save writes the email it is given, as for a new profile.
     */
    private fun saveEmail(email: String) {
        try {
            profileStore.update { it.copy(email = email) }
        } catch (e: ProfileFileException) {
            if (e.remedy != ProfileFileRemedy.RUN_SETUP) throw e
        }
    }

    private fun String.orNull(): String? = takeIf { it.isNotEmpty() }

    /** The values the VM prompts collect; either half of a pair may be blank, and a half-set pair stays disabled. */
    private data class VmSettings(
        val axonOpsOrg: String,
        val axonOpsKey: String,
        val tailscaleClientId: String,
        val tailscaleClientSecret: String,
    )
}
