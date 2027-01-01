package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.BindsWorkspace
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.services.WorkspaceBinding

/**
 * Binds an unbound workspace to the active profile before a [BindsWorkspace] command (`init`) runs.
 * It runs after the parse and before the profile setup gate, whose exit after a setup must not lose
 * the binding.
 */
class WorkspaceBindGate(
    private val context: Context,
    private val binding: WorkspaceBinding,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is BindsWorkspace }

    override fun check(call: GateCall): Int? {
        val active = context.activeProfile
        binding.bind(active.name, active.source)
        return null
    }
}
