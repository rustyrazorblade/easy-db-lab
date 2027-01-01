package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck

/**
 * Refuses a command whose workspace belongs to another profile or location, which would reach the
 * wrong account or region. It runs first, before profile setup, so a setup never starts for a
 * profile the workspace refuses: an unreadable `default-profile`, or a `state.local.json` that names
 * another profile or cannot be read. Before setup it compares no location. A target-less command
 * ([com.rustyrazorblade.easydblab.annotations.TargetLess]) skips it.
 */
class WorkspaceTargetGate(
    private val workspaceTarget: WorkspaceTargetCheck,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = !annotations.isTargetLess()

    override fun check(call: GateCall): Int? {
        workspaceTarget.verify()
        return null
    }
}
