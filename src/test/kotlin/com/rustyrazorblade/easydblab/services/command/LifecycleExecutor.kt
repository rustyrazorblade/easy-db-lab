package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.EnvVpcRestore
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import org.koin.core.Koin
import org.mockito.kotlin.mock

/**
 * The real executor over [koin]: the production gates from `commandLifecycleModule`, resolved now,
 * over whatever the test declared before the call, and the graph's context, tunnel holder and
 * resources. The one place a test builds the executor, so a constructor change edits one site.
 *
 * @param gates the gates; the production ones by default
 * @param hooks the post-success hooks; the graph's by default
 */
fun lifecycleExecutor(
    koin: Koin,
    gates: CommandGates = koin.get(),
    hooks: PostSuccessHooks = koin.get(),
): DefaultCommandExecutor =
    DefaultCommandExecutor(
        context = koin.get(),
        resourceManager = koin.get(),
        gates = gates,
        hooks = hooks,
        proxyPreflight = koin.get(),
        vpcRestore = EnvVpcRestore(koin.get(), lazy { koin.get() }),
        failureReporter = lazy { koin.get() },
    )

/**
 * Declares in [koin] the gate inputs a test graph does not bind: the workspace check, the one
 * tunnel holder the executor and the command share, and stand-ins for setup, Docker and resources.
 * The setup stand-in fails, because these tests run with a set-up profile.
 */
fun declareGateInputs(
    koin: Koin,
    workspaceTarget: WorkspaceTargetCheck,
    proxyPreflight: ProxyPreflight,
    profileSetup: ProfileSetupCommandProvider = ProfileSetupCommandProvider { error("profile setup must not run here") },
) {
    koin.declare(workspaceTarget, allowOverride = true)
    koin.declare(proxyPreflight, allowOverride = true)
    koin.declare(profileSetup, allowOverride = true)
    koin.declare(mock<DockerClientProvider>(), allowOverride = true)
    koin.declare(mock<ResourceManager>(), allowOverride = true)
}
