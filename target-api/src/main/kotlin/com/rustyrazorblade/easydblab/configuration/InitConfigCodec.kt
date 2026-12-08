package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.KSerializer

/**
 * The kotlinx serializer that writes and reads an [InitConfig] and its target's settings in
 * `state.json`. The cluster's target supplies it and [ClusterStateManager] registers it as the
 * contextual serializer of [InitConfig], so the neutral model names no target.
 *
 * It is its own type, not a bare `KSerializer`, so the Koin binding names exactly this role: no other
 * serializer bound elsewhere can stand in for it. 4b (#1270) moves the target settings under a
 * `target` key, registered per target, and replaces it.
 */
interface InitConfigCodec : KSerializer<InitConfig>
