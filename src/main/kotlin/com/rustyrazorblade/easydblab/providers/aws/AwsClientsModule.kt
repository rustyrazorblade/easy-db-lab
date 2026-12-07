package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.configuration.profile.DestinationRegion
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationRegion
import com.rustyrazorblade.easydblab.kernel.ProviderErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.ssm.RegionalSsmRoutes
import com.rustyrazorblade.easydblab.providers.aws.ssm.SdkSsmSessionTerminator
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmCliCredentials
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmProxyWrapper
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmSessionCommandBuilder
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmSessionTerminator
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmSshRoute
import com.rustyrazorblade.easydblab.providers.aws.ssm.regionalRemoteOperationsFor
import com.rustyrazorblade.easydblab.providers.ssh.DefaultSSHConnectionProvider
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.providers.ssh.LazySshRoute
import com.rustyrazorblade.easydblab.providers.ssh.SSHConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute
import org.koin.core.scope.Scope
import org.koin.dsl.bind
import org.koin.dsl.module
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.emr.EmrClient
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.opensearch.OpenSearchClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.servicequotas.ServiceQuotasClient
import software.amazon.awssdk.services.ssm.SsmClient
import software.amazon.awssdk.services.sts.StsClient
import java.time.Duration

/**
 * Creates a ClientOverrideConfiguration.
 * Note: AWS SDK instrumentation is handled automatically by the OpenTelemetry Java agent.
 */
private fun createClientOverrideConfig(): ClientOverrideConfiguration = ClientOverrideConfiguration.builder().build()

/**
 * Koin module for the AWS adapter's SDK-facing bindings.
 *
 * Provides the region, the credentials provider, the SDK clients, [AccountIdentity], [IamRoles],
 * [RegionalS3Clients], [RegionalEc2Clients], [AWSClientFactory], [AWSCredentialsManager] (a factory), the [AwsErrorHandler] registered as a
 * [ProviderErrorHandler], and the SSM Session Manager transport bindings. Its only edges outside
 * `providers/aws` are `configuration`, `events` and `Context`; the bindings of `services/aws`
 * classes live in `AwsServicesModule`.
 */
val awsClientsModule =
    module {
        // Recognises AWS credential and permission failures; takes no profile, so it resolves before one exists
        single { AwsErrorHandler() } bind ProviderErrorHandler::class

        // The active profile's AWS destination, read at each call; never bound as a value
        single<AwsDestinationAccess> { AwsDestinationAccess.from(get<ProfileAccess>()) }
        single<DestinationRegion> { AwsDestinationRegion(get()) }

        // Region and credentials do not change within a process, so they are read once
        single { Region.of(get<AwsDestinationAccess>().current().location.region) }

        single<AwsCredentialsProvider> { credentialsProviderFor(get<AwsDestinationAccess>().current().credentials) }

        // Provide AWS SDK clients as singletons with credentials and optional telemetry
        single {
            val overrideConfig = createClientOverrideConfig()
            IamClient
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        single {
            val overrideConfig = createClientOverrideConfig()
            Ec2Client
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        // Cross-region access: the account bucket need not be in the profile's region, and the
        // object store reaches it through this client (the registry certificate, `store-absent`).
        single {
            val overrideConfig = createClientOverrideConfig()
            S3Client
                .builder()
                .region(get<Region>())
                .crossRegionAccessEnabled(true)
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        single {
            val overrideConfig = createClientOverrideConfig()
            StsClient
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        single {
            val overrideConfig = createClientOverrideConfig()
            EmrClient
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        single {
            val overrideConfig = createClientOverrideConfig()
            OpenSearchClient
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        single {
            val overrideConfig = createClientOverrideConfig()
            ServiceQuotasClient
                .builder()
                .region(get<Region>())
                .credentialsProvider(get<AwsCredentialsProvider>())
                .overrideConfiguration(overrideConfig)
                .build()
        }

        // Account identity (STS) and IAM role operations, each a small interface
        single<AccountIdentity> { StsAccountIdentity(get<StsClient>()) }
        single<IamRoles> { AwsIamRoles(get<IamClient>(), get<AccountIdentity>()) }

        // Provide AWSClientFactory for creating AWS clients with custom credentials
        single<AWSClientFactory> { DefaultAWSClientFactory() }

        // Provide the credentials file manager for the AWS CLI (Packer, SSM sessions). A factory, not a
        // single: its credentials file is lazy, and a single would keep stale SSO credentials across
        // builds in REPL or Server mode.
        factory { AWSCredentialsManager(get<Context>().profileDir, get<AwsCredentialsProvider>()) }

        // S3 clients for a region named at call time (the account bucket's region)
        single { RegionalS3Clients(get<AwsCredentialsProvider>()) }

        // EC2 clients for a region named at call time (an AMI build's own region)
        single { RegionalEc2Clients(get<AwsCredentialsProvider>()) }

        // Role policy set for the EC2 instance role
        single { InstanceRolePolicies(get()) }

        // SSM Session Manager SSH transport, in the profile region
        single { ssmSessionCommands(get<Region>().id()) }

        single<SsmSessionTerminator> { ssmSessionTerminator(get<Region>().id()) }

        // The SSM route for a region named at call time (an AMI build's own region)
        single<RegionalSsmRoutes> {
            RegionalSsmRoutes { region, sshPort -> SsmSshRoute(ssmSessionCommands(region), sshPort, ssmSessionTerminator(region)) }
        }

        // The one SshRoute, chosen by the profile's SSH transport: the only place the transport is decided.
        // Lazy: the profile that names the transport does not exist yet while `profile setup` runs, and
        // Koin builds this route (through the SOCKS proxy) before that command starts.
        single<SshRoute> {
            LazySshRoute {
                val sshPort = get<SSHConfiguration>().sshPort
                when (get<AwsDestinationAccess>().current().sshTransport) {
                    SshTransport.Direct -> DirectSshRoute(sshPort)
                    SshTransport.Ssm -> SsmSshRoute(get(), sshPort, get())
                }
            }
        }

        // Remote operations for hosts in another region (an AMI build's own). Only the ssm transport is
        // bound to a region; direct dials the host's address from anywhere.
        factory {
            val destination = get<AwsDestinationAccess>().current()
            val config = get<SSHConfiguration>()
            regionalRemoteOperationsFor(
                shared = get(),
                transport = destination.sshTransport,
                profileRegion = destination.location.region,
                ssmRouteFor = { region -> get<RegionalSsmRoutes>().forRegion(region, config.sshPort) },
                connectionsOver = { route -> DefaultSSHConnectionProvider(config, route) },
            )
        }
    }

/** The SDK credentials provider for the profile's credential form. */
internal fun credentialsProviderFor(credentials: AwsCredentials): AwsCredentialsProvider =
    when (credentials) {
        is AwsCredentials.AwsProfile -> ProfileCredentialsProvider.create(credentials.name)
        is AwsCredentials.AccessKey ->
            StaticCredentialsProvider.create(AwsBasicCredentials.create(credentials.accessKeyId, credentials.secretAccessKey))
    }

/** The `aws ssm start-session` command lines for instances in [region], with the profile's credentials. */
private fun Scope.ssmSessionCommands(region: String): SsmSessionCommandBuilder {
    val destination = get<AwsDestinationAccess>()
    val credentialsManager = get<AWSCredentialsManager>()
    val profileDir = get<Context>().profileDir
    return SsmSessionCommandBuilder(
        region,
        { SsmCliCredentials.forCredentials(destination.current().credentials, credentialsManager) },
        sshProxyWrapper = { SsmProxyWrapper(profileDir).install() },
    )
}

/** Ends sessions in [region]; the client is built on first use, off the main thread, not at Koin resolution. */
private fun Scope.ssmSessionTerminator(region: String): SsmSessionTerminator {
    val credentials = get<AwsCredentialsProvider>()
    return SdkSsmSessionTerminator(credentials) {
        SsmClient
            .builder()
            .region(Region.of(region))
            .credentialsProvider(credentials)
            // Bounded per attempt and overall, so the SDK's retries fit in the stop's 20s budget.
            .overrideConfiguration { config ->
                config
                    .apiCallAttemptTimeout(Duration.ofSeconds(Constants.Ssm.TERMINATE_SESSION_ATTEMPT_TIMEOUT_SECONDS))
                    .apiCallTimeout(Duration.ofSeconds(Constants.Ssm.TERMINATE_SESSION_TIMEOUT_SECONDS))
            }.build()
    }
}
