package com.rustyrazorblade.easydblab.containers

enum class Containers(
    val containerName: String,
    val tag: String,
) {
    PACKER("hashicorp/packer", "full"),
    ;

    val imageWithTag: String
        get() = "$containerName:$tag"
}
