package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.AwsSdkStubs
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.configuration.aws.vpcSupplied
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.services.bringup.BringUpHarness
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * Tests how [Up] chooses the VPC CIDR: a random unused `10.X.0.0/16` when `init` left it unset,
 * retried with a different random block when creating the VPC fails. An explicit `--cidr` is used
 * as-is and never retried.
 */
class UpVpcCidrTest : UpTestFixture() {
    private val usedCidrs = listOf("10.0.0.0/16", "10.1.0.0/16")

    // Pipeline threads emit too: a plain list would lose or corrupt their events.
    private val emitted = CopyOnWriteArrayList<Event>()

    @BeforeEach
    fun captureEvents() {
        whenever(mockVpcService.listAllVpcCidrs()).thenReturn(usedCidrs)
        getKoin().get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    emitted += envelope.event
                }

                override fun close() = Unit
            },
        )
    }

    private fun newUp(seed: Int): Up = Up(tailnetRetryInterval = Duration.ZERO, random = Random(seed), timing = BringUpHarness.FAST)

    private fun vpcCreateFailure(): RuntimeException = AwsSdkStubs.ec2Failure("VPC create failed")

    private fun attemptedCidrs(count: Int): List<String> {
        val cidrs = argumentCaptor<String>()
        verify(mockVpcService, times(count)).createVpc(any(), cidrs.capture(), any())
        return cidrs.allValues
    }

    @Test
    fun `an unset CIDR becomes a random unused block that is announced, persisted and used for networking`() {
        val chosen =
            (0 until 20)
                .map { seed ->
                    resetMocksForRun()
                    val state = happyState(cidr = null)
                    clusterStateManager.replace(state)

                    newUp(seed).execute()

                    val cidr = attemptedCidrs(1).single()
                    assertThat(emitted.filterIsInstance<Event.Setup.AutoSelectedCidr>().map { it.cidr }).containsExactly(cidr)
                    assertThat(clusterStateManager.load().initConfig?.cidr).isEqualTo(cidr)
                    assertThat(firstSubnetCidr()).isEqualTo(CidrBlock(cidr).subnetCidr(0))
                    cidr
                }.toSet()

        assertThat(chosen).doesNotContainAnyElementsOf(usedCidrs)
        // Random, not first-free: different seeds choose different blocks.
        assertThat(chosen).hasSizeGreaterThan(1)
    }

    /** The CIDR the first subnet was asked for: the networking runs on the VPC's block. */
    private fun firstSubnetCidr(): String {
        val cidrs = argumentCaptor<String>()
        verify(mockVpcService, atLeastOnce()).findOrCreateSubnet(any(), any(), cidrs.capture(), any(), anyOrNull())
        return cidrs.firstValue
    }

    private fun resetMocksForRun() {
        clearInvocations(mockVpcService)
        emitted.clear()
    }

    @Test
    fun `a failed VPC creation retries with a different random unused block`() {
        val state = happyState(cidr = null)
        clusterStateManager.replace(state)
        whenever(mockVpcService.createVpc(any(), any(), any()))
            .thenThrow(vpcCreateFailure())
            .thenReturn("vpc-123")

        newUp(seed = 7).execute()

        val (failed, succeeded) = attemptedCidrs(2)
        assertThat(succeeded).isNotEqualTo(failed)
        assertThat(listOf(failed, succeeded)).doesNotContainAnyElementsOf(usedCidrs)
        assertThat(clusterStateManager.load().initConfig?.cidr).isEqualTo(succeeded)
        assertThat(clusterStateManager.load().vpcId).isEqualTo("vpc-123")
    }

    @Test
    fun `up fails after the fixed number of attempts, each on a different block`() {
        clusterStateManager.replace(happyState(cidr = null))
        whenever(mockVpcService.createVpc(any(), any(), any())).thenThrow(vpcCreateFailure())

        assertThatThrownBy { newUp(seed = 7).execute() }.hasMessageContaining("VPC create failed")

        val attempted = attemptedCidrs(Constants.Vpc.CIDR_AUTO_SELECT_MAX_ATTEMPTS)
        assertThat(attempted).doesNotHaveDuplicates().doesNotContainAnyElementsOf(usedCidrs)
    }

    /** Only an AWS failure gets a new block: any other failure would fail the same way on the next one. */
    @Test
    fun `a VPC creation that fails with a non-AWS error is not retried on another block`() {
        clusterStateManager.replace(happyState(cidr = null))
        whenever(mockVpcService.createVpc(any(), any(), any())).thenThrow(IllegalStateException("a defect"))

        assertThatThrownBy { newUp(seed = 7).execute() }.hasMessageContaining("a defect")

        attemptedCidrs(1)
    }

    @Test
    fun `resuming with a recorded VPC but no recorded CIDR adopts the VPC's actual CIDR`() {
        val state = happyState(cidr = null).apply { vpcId = "vpc-existing" }
        clusterStateManager.replace(state)
        whenever(mockVpcService.getVpcName("vpc-existing")).thenReturn("test-cluster")
        whenever(mockVpcService.getVpcCidr("vpc-existing")).thenReturn("10.42.0.0/16")

        newUp(seed = 7).execute()

        assertThat(clusterStateManager.load().initConfig?.cidr).isEqualTo("10.42.0.0/16")
        val subnetVpcs = argumentCaptor<String>()
        verify(mockVpcService, atLeastOnce()).findOrCreateSubnet(subnetVpcs.capture(), any(), any(), any(), anyOrNull())
        assertThat(subnetVpcs.allValues).containsOnly("vpc-existing")
        assertThat(firstSubnetCidr()).isEqualTo(CidrBlock("10.42.0.0/16").subnetCidr(0))
        verify(mockVpcService, never()).createVpc(any(), any(), any())
        assertThat(emitted.filterIsInstance<Event.Setup.AutoSelectedCidr>()).isEmpty()
    }

    @Test
    fun `a VPC supplied with --vpc keeps its tags, while the cluster's own VPC gets the bucket tag backfilled`() {
        // `up` records and tags the bucket `ensureAccountBucket` returns, whatever the state held before.
        val accountBucket = "easy-db-lab-test-bucket"
        listOf(true to false, false to true).forEach { (supplied, expectBackfill) ->
            resetMocksForRun()
            val state =
                happyState(cidr = "10.42.0.0/16").apply {
                    vpcId = "vpc-existing"
                    vpcSupplied = supplied
                    s3Bucket = "a-stale-bucket"
                }
            clusterStateManager.replace(state)
            whenever(mockVpcService.getVpcName("vpc-existing")).thenReturn("a-vpc")
            whenever(mockVpcService.getVpcTags("vpc-existing")).thenReturn(emptyMap())

            newUp(seed = 7).execute()

            assertThat(clusterStateManager.load().s3Bucket).isEqualTo(accountBucket)
            if (expectBackfill) {
                verify(mockVpcService).addTags(listOf("vpc-existing"), mapOf(Constants.Vpc.BUCKET_TAG_KEY to accountBucket))
            } else {
                verify(mockVpcService, never()).addTags(any(), any())
            }
        }
    }

    @Test
    fun `an explicit CIDR is used as-is and a failed creation is not retried`() {
        clusterStateManager.replace(happyState(cidr = "172.16.0.0/16"))
        whenever(mockVpcService.createVpc(any(), any(), any())).thenThrow(vpcCreateFailure())

        assertThatThrownBy { newUp(seed = 7).execute() }.hasMessageContaining("VPC create failed")

        verify(mockVpcService).createVpc(any(), eq("172.16.0.0/16"), any())
        assertThat(emitted.filterIsInstance<Event.Setup.AutoSelectedCidr>()).isEmpty()
    }

    @Test
    fun `a --tag naming the bucket tag key does not replace the bucket tag on a new VPC`() {
        val state = happyState(cidr = "10.42.0.0/16")
        clusterStateManager.replace(
            state.copy(initConfig = state.initConfig?.copy(tags = mapOf(Constants.Vpc.BUCKET_TAG_KEY to "user-value", "team" to "db"))),
        )

        newUp(seed = 7).execute()

        val tags = argumentCaptor<Map<String, String>>()
        verify(mockVpcService).createVpc(any(), any(), tags.capture())
        assertThat(tags.firstValue)
            .containsEntry(Constants.Vpc.BUCKET_TAG_KEY, "easy-db-lab-test-bucket")
            .containsEntry("team", "db")
    }
}
