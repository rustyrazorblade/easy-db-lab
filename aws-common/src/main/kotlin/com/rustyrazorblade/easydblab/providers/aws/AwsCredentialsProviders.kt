package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider

/**
 * The SDK credentials provider for the profile's credential form.
 *
 * It is public only because the AWS target modules build their Koin bindings on it
 * (`AwsClientsModule` binds the result as the one `AwsCredentialsProvider`), and Kotlin `internal`
 * does not cross modules. Other code takes that bound provider from Koin rather than calling this.
 */
fun credentialsProviderFor(credentials: AwsCredentials): AwsCredentialsProvider =
    when (credentials) {
        is AwsCredentials.AwsProfile -> ProfileCredentialsProvider.create(credentials.name)
        is AwsCredentials.AccessKey ->
            StaticCredentialsProvider.create(AwsBasicCredentials.create(credentials.accessKeyId, credentials.secretAccessKey))
    }
