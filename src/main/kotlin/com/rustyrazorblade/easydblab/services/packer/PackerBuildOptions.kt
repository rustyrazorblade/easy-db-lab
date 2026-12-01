package com.rustyrazorblade.easydblab.services.packer

import com.rustyrazorblade.easydblab.configuration.Arch

/**
 * What the image-build commands ask of one AMI build: where it runs, for which CPU architecture, as
 * a release or a timestamped build, and whether a failed build keeps its builders for debugging.
 * The commands read these from their options, so [Packer] knows nothing of the command line.
 *
 * @property region The AWS region the build runs in
 * @property arch The CPU architecture the image is built for
 * @property release Whether to stamp the image with the release version
 * @property keepOnError Whether a failed build leaves its builder instance and temporary key running
 */
data class PackerBuildOptions(
    val region: String,
    val arch: Arch,
    val release: Boolean,
    val keepOnError: Boolean,
)
