package com.rustyrazorblade.easydblab.configuration.aws

import com.fasterxml.jackson.databind.util.StdConverter
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.InitConfig

private val INIT_DEFAULTS = InitConfig()
private val AWS_DEFAULTS = AwsInitConfig()

/**
 * The `initConfig` object of `state.json`: every neutral [InitConfig] field and every
 * [AwsInitConfig] field side by side, in the order the file has always had them.
 *
 * [InitConfig] is written and read through this, so splitting out [AwsInitConfig] changed no path
 * in the file. A missing field reads as the [InitConfig] or [AwsInitConfig] default, as before the
 * split. Phase 4b moves the AWS fields under a `target` key and drops this.
 */
data class FlatInitConfig(
    val dbInstances: Int = INIT_DEFAULTS.dbInstances,
    val stressInstances: Int = INIT_DEFAULTS.stressInstances,
    val instanceType: String = INIT_DEFAULTS.instanceType,
    val stressInstanceType: String = INIT_DEFAULTS.stressInstanceType,
    val azs: List<String> = INIT_DEFAULTS.azs,
    val ami: String = AWS_DEFAULTS.ami,
    val region: String = INIT_DEFAULTS.region,
    val name: String = INIT_DEFAULTS.name,
    val ebsType: String = AWS_DEFAULTS.ebsType,
    val ebsSize: Int = AWS_DEFAULTS.ebsSize,
    val ebsIops: Int = AWS_DEFAULTS.ebsIops,
    val ebsThroughput: Int = AWS_DEFAULTS.ebsThroughput,
    val ebsOptimized: Boolean = AWS_DEFAULTS.ebsOptimized,
    val open: Boolean = INIT_DEFAULTS.open,
    val controlInstances: Int = INIT_DEFAULTS.controlInstances,
    val controlInstanceType: String = INIT_DEFAULTS.controlInstanceType,
    val tags: Map<String, String> = INIT_DEFAULTS.tags,
    val dbArch: String = INIT_DEFAULTS.dbArch,
    val appArch: String = INIT_DEFAULTS.appArch,
    val controlArch: String = INIT_DEFAULTS.controlArch,
    val sparkEnabled: Boolean = AWS_DEFAULTS.sparkEnabled,
    val sparkMasterInstanceType: String = AWS_DEFAULTS.sparkMasterInstanceType,
    val sparkWorkerInstanceType: String = AWS_DEFAULTS.sparkWorkerInstanceType,
    val sparkWorkerCount: Int = AWS_DEFAULTS.sparkWorkerCount,
    val sparkReleaseLabel: String = AWS_DEFAULTS.sparkReleaseLabel,
    val opensearchEnabled: Boolean = AWS_DEFAULTS.opensearchEnabled,
    val opensearchInstanceType: String = AWS_DEFAULTS.opensearchInstanceType,
    val opensearchInstanceCount: Int = AWS_DEFAULTS.opensearchInstanceCount,
    val opensearchVersion: String = AWS_DEFAULTS.opensearchVersion,
    val opensearchEbsSize: Int = AWS_DEFAULTS.opensearchEbsSize,
    val cidr: String? = INIT_DEFAULTS.cidr,
    val cni: CniMode = INIT_DEFAULTS.cni,
    val telemetryRedirect: TelemetryRedirect? = INIT_DEFAULTS.telemetryRedirect,
    val tenant: String = INIT_DEFAULTS.tenant,
) {
    /** The init config this object records, with its AWS fields as the target. */
    fun toInitConfig(): InitConfig =
        InitConfig(
            dbInstances = dbInstances,
            stressInstances = stressInstances,
            instanceType = instanceType,
            stressInstanceType = stressInstanceType,
            azs = azs,
            region = region,
            name = name,
            open = open,
            controlInstances = controlInstances,
            controlInstanceType = controlInstanceType,
            tags = tags,
            dbArch = dbArch,
            appArch = appArch,
            controlArch = controlArch,
            cidr = cidr,
            cni = cni,
            telemetryRedirect = telemetryRedirect,
            tenant = tenant,
            target = toAwsInitConfig(),
        )

    private fun toAwsInitConfig(): AwsInitConfig =
        AwsInitConfig(
            ami = ami,
            ebsType = ebsType,
            ebsSize = ebsSize,
            ebsIops = ebsIops,
            ebsThroughput = ebsThroughput,
            ebsOptimized = ebsOptimized,
            sparkEnabled = sparkEnabled,
            sparkMasterInstanceType = sparkMasterInstanceType,
            sparkWorkerInstanceType = sparkWorkerInstanceType,
            sparkWorkerCount = sparkWorkerCount,
            sparkReleaseLabel = sparkReleaseLabel,
            opensearchEnabled = opensearchEnabled,
            opensearchInstanceType = opensearchInstanceType,
            opensearchInstanceCount = opensearchInstanceCount,
            opensearchVersion = opensearchVersion,
            opensearchEbsSize = opensearchEbsSize,
        )

    companion object {
        /** The flat object for [config]; fails naming the target's kind for a target other than AWS. */
        fun of(config: InitConfig): FlatInitConfig {
            val aws =
                when (val target = config.target) {
                    is AwsInitConfig -> target
                    else -> error("state.json cannot save init settings for '${target.kind}' yet; it holds only AWS settings.")
                }
            return FlatInitConfig(
                dbInstances = config.dbInstances,
                stressInstances = config.stressInstances,
                instanceType = config.instanceType,
                stressInstanceType = config.stressInstanceType,
                azs = config.azs,
                ami = aws.ami,
                region = config.region,
                name = config.name,
                ebsType = aws.ebsType,
                ebsSize = aws.ebsSize,
                ebsIops = aws.ebsIops,
                ebsThroughput = aws.ebsThroughput,
                ebsOptimized = aws.ebsOptimized,
                open = config.open,
                controlInstances = config.controlInstances,
                controlInstanceType = config.controlInstanceType,
                tags = config.tags,
                dbArch = config.dbArch,
                appArch = config.appArch,
                controlArch = config.controlArch,
                sparkEnabled = aws.sparkEnabled,
                sparkMasterInstanceType = aws.sparkMasterInstanceType,
                sparkWorkerInstanceType = aws.sparkWorkerInstanceType,
                sparkWorkerCount = aws.sparkWorkerCount,
                sparkReleaseLabel = aws.sparkReleaseLabel,
                opensearchEnabled = aws.opensearchEnabled,
                opensearchInstanceType = aws.opensearchInstanceType,
                opensearchInstanceCount = aws.opensearchInstanceCount,
                opensearchVersion = aws.opensearchVersion,
                opensearchEbsSize = aws.opensearchEbsSize,
                cidr = config.cidr,
                cni = config.cni,
                telemetryRedirect = config.telemetryRedirect,
                tenant = config.tenant,
            )
        }
    }
}

/** Writes an [InitConfig] as its [FlatInitConfig]; named on [InitConfig]'s `@JsonSerialize`. */
class InitConfigToFlat : StdConverter<InitConfig, FlatInitConfig>() {
    override fun convert(value: InitConfig): FlatInitConfig = FlatInitConfig.of(value)
}

/** Reads an [InitConfig] from its [FlatInitConfig]; named on [InitConfig]'s `@JsonDeserialize`. */
class FlatToInitConfig : StdConverter<FlatInitConfig, InitConfig>() {
    override fun convert(value: FlatInitConfig): InitConfig = value.toInitConfig()
}
