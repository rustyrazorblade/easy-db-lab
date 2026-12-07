import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.kotlin.dsl.registerIfAbsent

/**
 * The lock every Docker-using test task holds while it runs.
 *
 * With `org.gradle.parallel=true`, two modules' integration tiers would otherwise start
 * TestContainers (K3s, LocalStack, Redis) on the same daemon at once. Each tier already sizes its
 * forks to the host, so two at once overcommit the machine and the containers time out. The
 * service allows one user at a time, across the whole build. The unit tiers take no lock: two
 * of them may overcommit the CPU for a while, which only slows them, since they wait on no
 * container. A new task that runs Docker must declare `usesService` on this service (root's
 * `dockerExec` does it for Exec tasks); nothing else notices a task that does not.
 */
abstract class DockerTestService : BuildService<BuildServiceParameters.None>

/** The name the build registers [DockerTestService] under. */
const val DOCKER_TEST_SERVICE = "dockerTests"

/** The build's one [DockerTestService]; a task that runs Docker declares `usesService` on it. */
fun Project.dockerTestService(): Provider<DockerTestService> =
    gradle.sharedServices.registerIfAbsent(DOCKER_TEST_SERVICE, DockerTestService::class) {
        maxParallelUsages.set(1)
    }
