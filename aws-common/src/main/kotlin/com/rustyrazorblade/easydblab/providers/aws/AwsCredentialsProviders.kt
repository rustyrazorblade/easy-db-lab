package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider

/** The SDK credentials provider for the profile's credential form. */
fun credentialsProviderFor(credentials: AwsCredentials): AwsCredentialsProvider =
    when (credentials) {
        is AwsCredentials.AwsProfile -> ProfileCredentialsProvider.create(credentials.name)
        is AwsCredentials.AccessKey ->
            StaticCredentialsProvider.create(AwsBasicCredentials.create(credentials.accessKeyId, credentials.secretAccessKey))
    }
