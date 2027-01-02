package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.get

/**
 * [WorkloadLifecycle] over the real [ClusterStateManager] on the test workspace's `state.json`: a
 * hook must see the record its transition made, so the record comes first.
 */
class WorkloadLifecycleTest : BaseKoinTest() {
    private lateinit var hooks: StateReadingHooks
    private lateinit var lifecycle: WorkloadLifecycle

    @BeforeEach
    fun setup() {
        val stateManager = get<ClusterStateManager>()
        stateManager.replace(
            ClusterState(
                name = "test-cluster",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
            ),
        )
        hooks = StateReadingHooks(stateManager)
        lifecycle = WorkloadLifecycle(stateManager, hooks)
    }

    @Test
    fun `startedRecordsTheWorkloadBeforeItsPostStartHooksRun`() {
        lifecycle.started("mydb")

        assertThat(hooks.seen).containsExactly("start mydb" to setOf("mydb"))
    }

    @Test
    fun `stoppedRemovesTheWorkloadBeforeItsPostStopHooksRun`() {
        lifecycle.started("mydb")
        lifecycle.started("other")

        lifecycle.stopped("mydb")

        assertThat(hooks.seen.last()).isEqualTo("stop mydb" to setOf("other"))
    }

    /** Records each hook it fires, with the running kits that `state.json` holds then. */
    private class StateReadingHooks(
        private val stateManager: ClusterStateManager,
    ) : KitHookExecutor {
        val seen: MutableList<Pair<String, Set<String>>> = mutableListOf()

        override fun firePostKitStart(triggeringKit: String) {
            seen += "start $triggeringKit" to stateManager.load().runningKits.toSet()
        }

        override fun firePostKitStop(triggeringKit: String) {
            seen += "stop $triggeringKit" to stateManager.load().runningKits.toSet()
        }
    }
}
