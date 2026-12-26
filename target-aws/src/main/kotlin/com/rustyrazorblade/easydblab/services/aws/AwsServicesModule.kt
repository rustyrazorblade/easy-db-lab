package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterDatastores
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsClusterDatastores
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.containers.BuildSites
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.AwsErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.IamRoles
import com.rustyrazorblade.easydblab.providers.aws.InstanceRolePolicies
import com.rustyrazorblade.easydblab.providers.aws.RegionalEc2Clients
import com.rustyrazorblade.easydblab.providers.aws.RegionalS3Clients
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.services.CompactorLeaseSource
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.LokiQueryService
import com.rustyrazorblade.easydblab.services.ObjectStore
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.SparkService
import org.koin.dsl.module
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.emr.EmrClient
import software.amazon.awssdk.services.opensearch.OpenSearchClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.servicequotas.ServiceQuotasClient
import java.io.File

/**
 * Koin module for the bindings of every `services/aws` class, plus the cloud-neutral interfaces
 * they implement ([ObjectStore], [SparkService]).
 *
 * The SDK clients, credentials and error handler are in `AwsClientsModule`, so the services layer
 * never constructs an SDK client.
 */
val awsServicesModule =
    module {
        // The account facts `up` checks before it launches anything, and the checks themselves
        single<AccountCapacity> { Ec2AccountCapacity(get<Ec2Client>(), get<ServiceQuotasClient>()) }
        single { LaunchCapacityPreflight(get(), get()) }

        // The reserved kit-ref targets (`cassandra`, `opensearch`) on an EC2 cluster
        single<ClusterDatastores> { AwsClusterDatastores() }

        // Provide EC2InstanceService as singleton
        single {
            EC2InstanceService(
                get<Ec2Client>(),
                get<EventBus>(),
                region = get<Region>().id(),
            )
        }

        // Provide AMIService as singleton (also serves as AMIValidator)
        single {
            AMIService(
                get<Ec2Client>(),
                get<EventBus>(),
                get<AccountIdentity>(),
            )
        }

        // Bind AMIValidator to the same AMIService instance
        single<AMIValidator> { get<AMIService>() }

        // Provide VpcService as singleton
        single<VpcService> {
            EC2VpcService(
                get<Ec2Client>(),
                get<EventBus>(),
            )
        }

        // Provide AwsInfrastructureService as singleton (handles both creation and teardown)
        single {
            AwsInfrastructureService(
                get<VpcService>(),
                get<EMRService>(),
                get<OpenSearchService>(),
                get<EventBus>(),
            )
        }

        // SSH ingress rules on the workspace cluster's security group (ingress allow / revoke)
        single<SshIngressService> {
            DefaultSshIngressService(
                get<ClusterStateManager>(),
                get<ExternalIpService>(),
                get<VpcService>(),
            )
        }

        single {
            AWSResourceSetupService(
                get<AccountIdentity>(),
                get<IamRoles>(),
                get<EventBus>(),
                get<InstanceRolePolicies>(),
                get<AwsErrorHandler>(),
            )
        }

        // The object store port's S3 adapter, as a singleton
        single<ObjectStore> { S3ObjectStore(get<S3Client>()) }

        // The kit storage contract's S3 adapter: the STORE_* variables every kit receives, from the
        // cluster state only
        single<KitStore> { S3KitStore() }

        // Provide SparkService implementation (EMR) as singleton
        single<SparkService> {
            EMRSparkService(
                get<EmrClient>(),
                get<ObjectStoreFiles>(),
                get<ClusterStateManager>(),
                get<LokiQueryService>(),
                get<EventBus>(),
                logsDir = get<Context>().workspaceDir(AwsConstants.EMR.LOCAL_LOGS_DIR).toPath(),
            )
        }

        // Provide EMRService as singleton
        single {
            EMRService(
                get<EmrClient>(),
                get<EventBus>(),
            )
        }

        // Provide OpenSearchService as singleton
        single {
            OpenSearchService(
                get<OpenSearchClient>(),
                get<IamRoles>(),
                get<AccountIdentity>(),
                get<EventBus>(),
                get<AwsErrorHandler>(),
            )
        }

        // The one S3 bucket adapter, also bound as its S3BucketAdmin contract
        single { AwsS3BucketService(get<S3Client>(), get<AccountIdentity>()) }
        single<S3BucketAdmin> { get<AwsS3BucketService>() }

        // Provide AMIResolver as singleton
        single<AMIResolver> {
            DefaultAMIResolver(get<AMIService>())
        }

        // Provide InstanceSpecFactory as singleton
        single<InstanceSpecFactory> { DefaultInstanceSpecFactory() }

        // The data-bucket side of `down`: stops request metrics, deletes empty data buckets
        factory { DataBucketTeardown(get(), get()) }

        // EMR provisioning service for Spark cluster creation
        single<EMRProvisioningService> {
            DefaultEMRProvisioningService(
                get<EMRService>(),
                get<ObjectStoreFiles>(),
                get<TemplateService>(),
                get<EventBus>(),
            )
        }

        // Creates the EC2 key pair profile setup needs and saves its name into the profile
        factory {
            AwsKeyPairService(
                get(),
                get(),
                get<AwsErrorHandler>(),
                get<ProfileStore>(),
            )
        }

        factory { ProfileResourceMarkers(get(), get(), get()) }

        // Where an AMI build runs: the packer network, key pair and builders in the build's own region
        factory<BuildSites> {
            val regionalEc2 = get<RegionalEc2Clients>()
            val eventBus = get<EventBus>()
            val emrService = get<EMRService>()
            val openSearchService = get<OpenSearchService>()
            AwsBuildSites(
                ec2For = regionalEc2::forRegion,
                infrastructureFor = { vpcService -> AwsInfrastructureService(vpcService, emrService, openSearchService, eventBus) },
                eventBus = eventBus,
                externalIpService = get(),
                profile = get(),
                profileKeyFile = File(get<Context>().profileDir, Constants.ConfigPaths.PROFILE_SSH_KEY_FILE),
            )
        }

        factory { BucketRegion(get()) }
        factory<CompactorLeaseSource> { S3CompactorLeaseSource(get(), get<RegionalS3Clients>()::forRegion) }
        factory { AccountBucketSetup(get(), get(), get(), get(), bucketRegion = { bucket -> get<BucketRegion>().of(bucket) }) }
    }
