package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.modules.SerializersModule
import org.koin.core.module.Module

/**
 * One deployment target, such as AWS, as the core sees it.
 *
 * Each target module implements this once and lists the class in
 * `META-INF/services/com.rustyrazorblade.easydblab.configuration.TargetPlugin`. [TargetPlugins] loads
 * every one it finds, so the core names no target: it finds a plugin by [type] and asks it.
 *
 * No member except [setupModule] and [module] builds a client or does I/O, and those two only when
 * Koin resolves a binding. Loading a plugin only reads these
 * values, so a plugin that is on the classpath but not used costs nothing.
 */
interface TargetPlugin {
    /** The `type` key of this target's destination in `profile.yaml`, such as `aws`. */
    val type: String

    /** The target's name as the user reads it, such as `AWS`; the destination picker (#1331) shows it. */
    val displayName: String

    /**
     * Whether every command works on this target; a target that is still being built is not. The
     * preview gate (#1331) offers an incomplete target only when the user names it.
     */
    val complete: Boolean

    /** Whether `init` can create a cluster on this target; the preview gate (#1331) refuses `init` when it cannot. */
    val initAvailable: Boolean

    /**
     * Whether this target's nodes are virtual machines easy-db-lab reaches over SSH, as opposed to
     * pods on a Kubernetes cluster. It has no default: each target states it.
     *
     * Two things read it. Profile setup asks the AxonOps and Tailscale questions only for a target
     * that is a VM, because those agents install on a host. Later, the commands that only make sense
     * on VMs read it too (#1304). If AxonOps runs on containers, the setup gate splits from this
     * value instead of widening it (#1394, decision 3).
     */
    val isVm: Boolean

    /**
     * This target's subclasses of the open model types: its destination, location, infrastructure
     * and init settings, and each of its [com.rustyrazorblade.easydblab.events.Event.Provider]
     * events under `polymorphic(Event::class)`. [TargetPlugins] merges them and fails at load when
     * two owners register one serial name.
     */
    val serializers: SerializersModule

    /**
     * The Koin bindings that this target's profile setup needs; empty when the core binds them. The
     * destination picker (#1331) builds it, and the Kubernetes setup flow (#1332) is the first to bind
     * anything.
     */
    fun setupModule(): Module

    /**
     * The Koin bindings this target's commands need for [target], the workspace's recorded target
     * (null before `init`). `CommandExecutor` loads it once per Koin graph, after the profile check,
     * for the active profile's destination only, with overrides off: a plugin never replaces a root
     * binding, and a collision fails the command. Empty by default; the AWS target binds nothing
     * here while root still loads its modules (#1089).
     */
    fun module(target: Target?): Module = Module()
}
