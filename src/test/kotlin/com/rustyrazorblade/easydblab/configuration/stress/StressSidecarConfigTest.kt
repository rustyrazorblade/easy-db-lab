package com.rustyrazorblade.easydblab.configuration.stress

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [StressSidecarConfig] owns the OTel sidecar's collector config. The real config resource is rendered.
 */
class StressSidecarConfigTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> {
                    mock<ClusterStateManager>().also {
                        whenever(
                            it.load(),
                        ).thenReturn(ClusterState(name = "test"))
                    }
                }
                single { TemplateService(get(), get()) }
            },
        )

    private fun sidecarConfig() = StressSidecarConfig(getKoin().get())

    @Test
    fun `renders the collector config the sidecar runs`() {
        val rendered = sidecarConfig().render()

        assertThat(rendered).contains("receivers:").contains("exporters:")
    }
}
