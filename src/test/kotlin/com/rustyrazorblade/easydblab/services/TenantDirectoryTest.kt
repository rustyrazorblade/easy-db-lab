package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.grafana.TenantSet
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Which directories under `mimir/` count as tenants. The store is the real [InMemoryObjectStore],
 * which answers a non-recursive listing with its directories, as S3 does with a delimiter.
 */
class TenantDirectoryTest {
    private val objectStore = InMemoryObjectStore()

    private fun seed(vararg keys: String) =
        keys.forEach { objectStore.put(ByteArray(0), ClusterStoragePath.fromKey("acct", it), "text/plain") }

    @Test
    fun `tenant directories are kept, Mimir's own directory is dropped, the home tenant is added, and all are sorted`() {
        seed(
            "mimir/zeta/blocks/a",
            "mimir/__mimir_cluster/b",
            "mimir/acme/c",
            "mimir/Bad.Name/d",
            "mimir/index/e",
            "loki/other/f",
        )

        val tenants = TenantDirectory(objectStore).list("acct", home = "lab")

        assertThat(tenants).isEqualTo(TenantSet("lab", listOf("acme", "lab", "zeta")))
    }

    @Test
    fun `an empty store still yields the home tenant, once`() {
        assertThat(TenantDirectory(objectStore).list("acct", home = "default").all).containsExactly("default")
        assertThat(TenantDirectory.tenantsFrom(listOf("default"), "default").all).containsExactly("default")
    }
}
