package com.rustyrazorblade.easydblab.configuration

import com.fasterxml.jackson.databind.module.SimpleModule

/**
 * The Jackson module that writes and reads an [InitConfig] and its target's settings in
 * `state.json`. The cluster's target supplies it and [ClusterStateManager] registers it.
 *
 * It is its own type, not a bare Jackson `Module`, so the Koin binding names exactly this role: a
 * second Jackson module bound anywhere else cannot stand in for it.
 */
abstract class InitConfigCodec(
    name: String,
) : SimpleModule(name)
