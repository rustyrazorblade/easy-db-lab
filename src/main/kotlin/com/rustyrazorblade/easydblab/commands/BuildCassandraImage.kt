package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.annotations.RequireDocker
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.mixins.BuildArgsMixin
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.region
import com.rustyrazorblade.easydblab.services.aws.AWSResourceSetupService
import com.rustyrazorblade.easydblab.services.aws.ProfileResourceMarkers
import com.rustyrazorblade.easydblab.services.packer.Packer
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin

/**
 * Build the Cassandra AMI image.
 */
@RequireDocker
@RequireProfileSetup
@Command(
    name = "build-cassandra",
    description = ["Build the Cassandra image"],
)
class BuildCassandraImage : PicoBaseCommand() {
    @Mixin
    var buildArgs = BuildArgsMixin()

    private val awsResourceSetupService: AWSResourceSetupService by inject()
    private val profileResourceMarkers: ProfileResourceMarkers by inject()
    private val awsDestination: AwsDestinationAccess by inject()

    override fun execute() {
        // The profile region unless the command line names another
        if (buildArgs.region.isBlank()) {
            buildArgs.region = awsDestination.current().region
        }

        // Ensure AWS infrastructure (IAM roles, S3) exists first
        awsResourceSetupService.ensureAWSResources()
        // Ensure the account bucket exists so the S3 build cache is active (migrates old profiles),
        // and give it and the key pair any marker tag they lack
        profileResourceMarkers.ensureAccountBucketAndKeyPair()

        // The packer network is ensured by the build itself, in the build region (see Packer).
        val packer = Packer(context, "cassandra")
        packer.build("cassandra.pkr.hcl", buildArgs.toPackerBuildOptions())
    }
}
