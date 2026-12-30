package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.events.EventBus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The EKS target is a preview: the picker offers it only when the preview gate names it. */
class AwsEksPreviewTest {
    private fun enabledWith(environment: Map<String, String>): List<String> =
        PreviewDestinations(ProcessEnvironment(environment), TargetPlugins.load(), EventBus()).enabled().map { it.type }

    @Test
    fun `aws-eks is not offered without the preview gate`() {
        assertThat(enabledWith(emptyMap())).doesNotContain(AwsEksDestination.TYPE)
    }

    @Test
    fun `aws-eks is offered when the preview gate names it`() {
        assertThat(enabledWith(mapOf(Constants.Environment.PREVIEW_DESTINATIONS to AwsEksDestination.TYPE)))
            .contains(AwsEksDestination.TYPE)
    }
}
