package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.CassandraBuildManifest
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.EventBus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.component.get
import java.io.File

/**
 * The build catalog over an in-memory store: where a published build lands, that the listing reads
 * it back, and that the tarball URI handed to the nodes is the store's own URI for the key the
 * tarball was uploaded to, not the scheme-free path.
 */
class CassandraBuildCatalogTest : BaseKoinTest() {
    private val store = InMemoryObjectStore()
    private lateinit var catalog: CassandraBuildCatalog

    private val manifest =
        CassandraBuildManifest(
            name = "5.1-20261205-abc1234-jdk17",
            baseVersion = "5.1",
            javaVersion = "17",
            gitSha = "abc1234def",
            gitShortSha = "abc1234",
            gitBranch = "trunk",
            builtAt = "2026-12-05T00:00:00Z",
            builtBy = TestProfiles.EMAIL,
            tarball = "apache-cassandra-5.1.tar.gz",
            tarballBytes = 4,
            tarballSha256 = "00",
        )

    @BeforeEach
    fun setUp() {
        get<ProfileStore>().replace(TestProfiles.profile(accountBucket = BUCKET))
        catalog = CassandraBuildCatalog(ObjectStoreFiles(store, get<EventBus>()), get())
    }

    @Test
    fun `a published build is listed, and its directory and tarball URIs name the keys it was uploaded to`(
        @TempDir dir: File,
    ) {
        val tarball = File(dir, manifest.tarball).also { it.writeText("tgz!") }

        val published = catalog.publish(manifest, tarball)
        val uri = catalog.tarballUri(manifest)

        assertThat(catalog.list()).containsExactly(manifest)
        assertThat(published).isEqualTo("mem://$BUCKET/cassandra-builds/${manifest.name}")
        assertThat(uri).isEqualTo("mem://$BUCKET/cassandra-builds/${manifest.name}/${manifest.tarball}")
        val path = store.parseUri(uri)
        assertThat(path).isNotNull
        assertThat(path?.let { store.get(it) }).isEqualTo("tgz!".toByteArray())
    }

    private companion object {
        const val BUCKET = "acct-bucket"
    }
}
