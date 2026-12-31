package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.commands.BuildImage
import com.rustyrazorblade.easydblab.commands.SetupProfileException
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.configuration.profile.AxonOps
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileRemedy
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.Tailscale
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsSetupPaths
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader
import com.rustyrazorblade.easydblab.configuration.profile.aws.aws
import com.rustyrazorblade.easydblab.configuration.profile.aws.region
import com.rustyrazorblade.easydblab.configuration.profile.aws.withAws
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import com.rustyrazorblade.easydblab.providers.aws.BucketAnswer
import com.rustyrazorblade.easydblab.providers.aws.BucketOwnership
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.aws.AMIValidationException
import com.rustyrazorblade.easydblab.services.aws.AMIValidator
import com.rustyrazorblade.easydblab.services.aws.AWSResourceSetupService
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialSetup
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialsRejectedException
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import com.rustyrazorblade.easydblab.services.aws.AwsKeyPairService
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.SavedAwsAccess
import com.rustyrazorblade.easydblab.services.aws.ValidatedAwsAccess
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion as Keys

/**
 * The AWS destination part of profile setup: it asks for the region, the credentials and the SSH
 * transport, checks them, and creates the account resources every cluster needs. The email, AxonOps
 * and Tailscale settings are the shared part's ([SharedSetupPart]); this flow receives the email in
 * [DestinationSetup].
 *
 * The destination picker (`profile setup`) runs it when the saved profile's type is AWS, or when the
 * user picks AWS for a new profile. Re-running setup on a complete profile reviews its optional
 * settings only.
 *
 * It prefills from the saved values (`ProfileStore.loadForSetup`) as flat keys ([AwsSetupPaths]),
 * for the current `profile.yaml` or an earlier `settings.yaml`, so a value that does not parse, such
 * as an unknown SSH transport, is reported and asked for again instead of stopping the command that
 * fixes it.
 *
 * The setup process follows these phases:
 * 1. Check if profile already exists (review path if complete)
 * 2. Collect core credentials (region, AWS profile or access key/secret)
 * 3. Validate AWS credentials (retry on failure)
 * 4. Save the profile with the email it was given, then ask the SSH transport
 * 5. Ensure AWS resources exist (key pair, IAM roles, S3 bucket, VPC, AMI)
 *
 * It is a [KoinComponent] in the root application, the one flow outside its plugin's setup module;
 * root binds it under `named(AwsDestination.TYPE)` until the AWS flow moves into the AWS setup
 * module.
 */
class AwsProfileSetupFlow :
    ProfileSetupFlow,
    KoinComponent {
    private val profileStore: ProfileStore by inject()
    private val awsResourceSetup: AWSResourceSetupService by inject()
    private val awsInfra: AwsInfrastructureService by inject()
    private val s3BucketService: AwsS3BucketService by inject()
    private val amiValidator: AMIValidator by inject()
    private val commandExecutor: CommandExecutor by inject()
    private val prompter: Prompter by inject()
    private val prompts: SetupPrompts by inject()
    private val awsClientFactory: AWSClientFactory by inject()
    private val keyPairService: AwsKeyPairService by inject()
    private val externalIpService: ExternalIpService by inject()
    private val eventBus: EventBus by inject()
    private val context: Context by inject()
    private val credentialSetup by lazy {
        AwsCredentialSetup(prompter, prompts, awsClientFactory, eventBus) { accountId ->
            AWSPolicy.UserIAM.load(accountId, AWSPolicy.UserIAM.VM_SETUP_NAMES)
        }
    }

    /** Whether the welcome text has printed in this setup, so a full setup does not print it twice. */
    private var welcomed = false

    override fun welcome() {
        eventBus.emit(Event.Setup.WelcomeMessage(context.profile))
        welcomed = true
    }

    override fun run(setup: DestinationSetup) {
        // The shared part saved the email before this runs, so the completeness check sees it.
        val values = AwsSetupPaths.setupValues(setup.saved?.paths.orEmpty()) + (Keys.EMAIL to setup.email)

        if (isFullySetUp(profileFrom(values))) {
            handleExistingProfile(values)
            return
        }

        runFullSetup(values, setup.email, setup.replaced)
    }

    /**
     * Reviews a complete profile's destination: the key pair and bucket markers, and the SSH
     * transport. The shared part reviews the optional settings that follow.
     */
    private fun handleExistingProfile(saved: Map<String, String>) {
        eventBus.emit(Event.Setup.ProfileAlreadyConfigured(context.profile))
        val reviewed = loadOrRepair(saved)
        val destination = reviewed.profile.aws

        // A profile made before the easy_db_lab marker has a bucket and key pair with only the
        // legacy one. This needs working credentials, and runs before the prompts so a failure
        // (expired credentials, a key pair that no longer exists) stops setup before any change.
        // A complete profile always names a bucket; the check only guards a profile read without one.
        if (destination.accountBucket.isNotBlank()) s3BucketService.ensureMarkerTags(destination.accountBucket)
        keyPairService.ensureMarkerTags(destination)

        if (!reviewed.transportAsked) {
            val transport = promptForSshTransport(destination.sshTransport)
            profileStore.update { it.withAws { aws -> aws.copy(sshTransport = transport) } }
            eventBus.emit(Event.Setup.ConfigSectionSaved)
        }
    }

    /**
     * The saved profile, loaded once. A saved value this version cannot decode (an unknown SSH
     * transport, a value of the wrong form) makes every load of the profile fail, and with it every AWS
     * client this command builds from the profile. Such a profile is saved again from the flat setup
     * values, so the rest of setup can use it. A bad transport is reported and asked for first.
     *
     * A destination type this version does not know never reaches the repair: [ProfileStore.loadForSetup]
     * fails on it first, because a rebuild as AWS would lose the fields only that type knows.
     */
    private fun loadOrRepair(saved: Map<String, String>): ReviewedProfile {
        val unreadable = saved[Keys.SSH_TRANSPORT]?.takeIf { SshTransport.parse(it) == null }
        if (unreadable == null) loadIfDecodes()?.let { return ReviewedProfile(it, transportAsked = false) }

        val transport =
            unreadable?.let {
                eventBus.emit(Event.Setup.InvalidSshTransport(it, SshTransport.entries.map { entry -> entry.configValue }))
                promptForSshTransport(SshTransport.Direct)
            }
        val rebuilt = profileFrom(saved) ?: throw SetupProfileException("The saved profile has no credentials")
        val repaired = transport?.let { chosen -> rebuilt.withAws { it.copy(sshTransport = chosen) } } ?: rebuilt
        profileStore.replace(repaired)
        return ReviewedProfile(repaired, transportAsked = transport != null)
    }

    /**
     * The saved profile, or null when it fails in a way setup repairs. Any other failure (a file that
     * changed under this command and no longer parses) is the user's to fix and is rethrown.
     */
    private fun loadIfDecodes(): Profile? =
        try {
            profileStore.load()
        } catch (e: ProfileFileException) {
            if (e.remedy != ProfileFileRemedy.RUN_SETUP) throw e
            null
        }

    /** The profile the review continues from, and whether the transport was already asked for, so it is not asked twice. */
    private data class ReviewedProfile(
        val profile: Profile,
        val transportAsked: Boolean,
    )

    /**
     * Runs the full setup process for new profiles.
     */
    private fun runFullSetup(
        saved: Map<String, String>,
        email: String,
        replaced: SavedSetup?,
    ) {
        if (!welcomed) welcome()

        // Retry loop for credential collection and validation
        val core = collectAndValidateCredentials(saved)

        // The keep decision comes before the save, so a failure in it leaves the replaced profile as it was,
        // and a later failure leaves the kept bucket in the file.
        profileStore.replace(createInitialProfile(core, saved + keptAccountBucket(replaced, core), email))
        eventBus.emit(Event.Setup.CredentialsSaved)

        saveSshTransport(saved)

        ensureAwsResources(core)
    }

    /**
     * The account bucket a profile that starts again keeps, as the saved bucket value; empty when it
     * keeps none. The bucket stays when the region is the one the replaced profile held and the new
     * credentials own the bucket (the same account); otherwise the new profile gets a new bucket later
     * in setup. The key pair is never kept.
     *
     * The ownership check is built from [core], the credentials just validated, never from the clients
     * the command holds: those read the saved profile, which is still the replaced one.
     */
    private fun keptAccountBucket(
        replaced: SavedSetup?,
        core: ValidatedAwsAccess,
    ): Map<String, String> {
        val old = AwsSetupPaths.setupValues(replaced?.paths.orEmpty())
        val bucket = old[Keys.S3_BUCKET].orEmpty()
        if (bucket.isBlank() || old[Keys.REGION] != core.region) return emptyMap()
        val answer = createBucketOwnership(core).use { it.answer(bucket) }
        if (answer != BucketAnswer.OWNED) {
            eventBus.emit(Event.Setup.AccountBucketNotKept(bucket, answer.status))
            return emptyMap()
        }
        eventBus.emit(Event.Setup.AccountBucketKept(bucket))
        return mapOf(Keys.S3_BUCKET to bucket)
    }

    /** The ownership check for the credential form the user gave. */
    private fun createBucketOwnership(core: ValidatedAwsAccess): BucketOwnership =
        when (val credentials = core.credentials) {
            is AwsCredentials.AwsProfile -> awsClientFactory.createBucketOwnershipWithProfile(credentials.name, core.region)
            is AwsCredentials.AccessKey ->
                awsClientFactory.createBucketOwnership(credentials.accessKeyId, credentials.secretAccessKey, core.region)
        }

    /**
     * Asks for and checks the region and credentials ([AwsCredentialSetup]), starting from the saved values.
     * @throws SetupProfileException if the region or credentials are still rejected on the last attempt
     */
    private fun collectAndValidateCredentials(saved: Map<String, String>): ValidatedAwsAccess {
        val savedAccess =
            SavedAwsAccess(
                region = saved[Keys.REGION],
                awsProfile = saved[Keys.AWS_PROFILE],
                accessKey = saved[Keys.AWS_ACCESS_KEY],
                secret = saved[Keys.AWS_SECRET],
            )
        return try {
            credentialSetup.collect(savedAccess)
        } catch (e: AwsCredentialsRejectedException) {
            throw SetupProfileException(e.message.orEmpty(), e.cause)
        }
    }

    companion object {
        private val reader = LegacyAwsProfileReader()

        /**
         * The profile the flat setup [values] describe, or null when they hold no credentials. A saved
         * SSH transport that does not parse is left out, so the profile reads as using the default;
         * setup reports the bad value and asks for it.
         */
        internal fun profileFrom(values: Map<String, String>): Profile? {
            val transport = values[Keys.SSH_TRANSPORT]
            val readable = if (transport != null && SshTransport.parse(transport) == null) values - Keys.SSH_TRANSPORT else values
            return reader.migrate(readable)
        }

        /**
         * Whether [profile] has nothing left to create: an email and region, a way to authenticate
         * (which a [Profile] always has), and the key pair and bucket every cluster needs. A profile
         * missing any of these takes the full setup path, which keeps the values it has and creates
         * the rest; the review path only re-prompts optional fields and would leave it incomplete.
         */
        internal fun isFullySetUp(profile: Profile?): Boolean {
            // profileFrom builds only AWS profiles, so the destination is always AWS here.
            val destination = profile?.aws ?: return false
            return profile.email.isNotBlank() &&
                destination.region.isNotBlank() &&
                destination.keyName.isNotBlank() &&
                destination.accountBucket.isNotBlank()
        }
    }

    /**
     * The profile setup first saves: the validated credentials and region, with every other value
     * the saved profile already held.
     */
    private fun createInitialProfile(
        core: ValidatedAwsAccess,
        saved: Map<String, String>,
        email: String,
    ): Profile {
        val value = { key: String -> saved[key].orEmpty() }
        return Profile(
            email = email,
            destination =
                AwsDestination.inRegion(
                    region = core.region,
                    credentials = core.credentials,
                    keyName = value(Keys.KEY_NAME),
                    accountBucket = value(Keys.S3_BUCKET),
                    sshTransport = existingSshTransport(saved) ?: SshTransport.Direct,
                ),
            tailscale =
                Tailscale.orNull(
                    value(Keys.TAILSCALE_CLIENT_ID),
                    value(Keys.TAILSCALE_CLIENT_SECRET),
                    saved[Keys.TAILSCALE_TAG] ?: Constants.Tailscale.DEFAULT_DEVICE_TAG,
                ),
            axonOps = AxonOps.orNull(value(Keys.AXONOPS_ORG), value(Keys.AXONOPS_KEY)),
        )
    }

    /** Asks how SSH reaches the nodes unless the profile holds a transport, and saves it into the profile. */
    private fun saveSshTransport(saved: Map<String, String>) {
        val transport = existingSshTransport(saved) ?: promptForSshTransport(SshTransport.Direct)
        profileStore.update { it.withAws { aws -> aws.copy(sshTransport = transport) } }
        eventBus.emit(Event.Setup.ConfigurationSaved)
    }

    /**
     * Asks how SSH should reach cluster nodes, re-asking until the answer is a known transport.
     * Empty input keeps [current]. The value is not secret, so unlike [SetupPrompts.promptForUpdate] it is
     * shown unmasked.
     */
    private fun promptForSshTransport(current: SshTransport): SshTransport {
        eventBus.emit(Event.Setup.SshTransportConfigHeader)
        val choices = SshTransport.entries.map { it.configValue }
        val question = "SSH transport (${choices.joinToString(", ")})? [${current.configValue}]"

        while (true) {
            val answer = prompter.prompt(question, "")
            if (answer.isBlank()) return current
            SshTransport.parse(answer)?.let { return it }
            eventBus.emit(Event.Setup.InvalidSshTransport(answer, choices))
        }
    }

    /** The transport already saved in [saved], or null when absent or unrecognized. */
    private fun existingSshTransport(saved: Map<String, String>): SshTransport? = saved[Keys.SSH_TRANSPORT]?.let { SshTransport.parse(it) }

    /**
     * Ensures all required AWS resources exist. Each step reads the profile as saved now, so a key
     * pair or bucket an earlier step saved is the one a later step, the AMI build among them, sees.
     */
    private fun ensureAwsResources(core: ValidatedAwsAccess) {
        ensureKeyPair(core)
        ensureIamRoles()
        ensureS3Bucket()
        ensurePackerVpc()
        ensureAmi(core.region)
    }

    /**
     * Generates an AWS key pair if the profile names none; the key pair service saves its name.
     */
    private fun ensureKeyPair(core: ValidatedAwsAccess) {
        val destination = profileStore.load().aws
        if (destination.keyName.isBlank()) {
            eventBus.emit(Event.Setup.GeneratingKeyPair)
            keyPairService.generate(core.region, core.credentials)
            eventBus.emit(Event.Setup.KeyPairSaved)
        } else {
            keyPairService.ensureMarkerTags(destination)
        }
    }

    /**
     * Ensures IAM roles are configured.
     */
    private fun ensureIamRoles() {
        eventBus.emit(Event.Setup.IamRolesConfiguring)
        awsResourceSetup.ensureAWSResources()
        eventBus.emit(Event.Setup.IamRolesValidated)
    }

    /**
     * Creates an S3 bucket for shared resources if one doesn't exist, and gives an existing one
     * any marker tag it lacks. The bucket service saves a new bucket's name into the profile.
     */
    private fun ensureS3Bucket() {
        s3BucketService.ensureMarkedAccountBucket()
    }

    /**
     * Creates Packer VPC infrastructure.
     */
    private fun ensurePackerVpc() {
        eventBus.emit(Event.Setup.PackerVpcCreating)
        awsInfra.ensurePackerInfrastructure(Constants.Network.SSH_PORT, externalIpService.getExternalCidr())
        eventBus.emit(Event.Setup.PackerVpcReady)
    }

    /**
     * Validates that a required AMI exists, offering to build one if not found.
     */
    private fun ensureAmi(region: String) {
        eventBus.emit(Event.Setup.CheckingAmi)
        val archType = Arch.AMD64

        try {
            amiValidator.validateAMI(overrideAMI = "", requiredArchitecture = archType)
            eventBus.emit(Event.Setup.AmiFound(archType.type))
        } catch (e: AMIValidationException.NoAMIFound) {
            handleMissingAmi(archType, region)
        }
    }

    /**
     * Handles the case when no AMI is found - prompts user and optionally builds one.
     */
    private fun handleMissingAmi(
        archType: Arch,
        region: String,
    ) {
        eventBus.emit(Event.Setup.AmiNotFound(archType.type))

        val proceed = prompter.prompt("Press Enter to start building the AMI, or type 'skip' to exit setup", "")

        if (proceed.equals("skip", ignoreCase = true)) {
            eventBus.emit(Event.Setup.AmiSkipped)
            return
        }

        buildAmi(archType, region)
    }

    /**
     * Builds an AMI for the specified architecture.
     */
    private fun buildAmi(
        archType: Arch,
        region: String,
    ) {
        runCatchingException {
            eventBus.emit(Event.Setup.AmiBuildStarting(archType.type))

            val exitCode =
                commandExecutor.execute {
                    BuildImage().apply {
                        buildArgs.arch = archType
                        buildArgs.region = region
                    }
                }

            // The executor reports a failed build by its exit code, not by throwing.
            if (exitCode == 0) {
                eventBus.emit(Event.Setup.AmiBuildSuccess)
            } else {
                eventBus.emit(Event.Setup.AmiBuildFailed("build-image exited with code $exitCode", archType.type, region))
            }
        }.onFailure { buildError ->
            eventBus.emit(Event.Setup.AmiBuildFailed(buildError.message ?: "unknown error", archType.type, region))
        }
    }
}
