package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.LegacyStateRead
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers

/**
 * The `state.json` format a test's `ClusterStateManager` uses: the AWS registrations, and a legacy
 * read that leaves the file as it is.
 *
 * A test writes its states with `replace`, so they already record a target. Root's
 * `LegacyTargetReadTest` and `ClusterStateGoldenTest` read pre-4b files with the real legacy read.
 */
fun awsStateFormat(): ClusterStateFormat = ClusterStateFormat(awsStateSerializers, LegacyStateRead { it })
