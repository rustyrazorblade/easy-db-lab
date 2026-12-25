package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore

/**
 * The one check for a kit name typed by a user or read back from a kit's recorded args.
 *
 * A kit name becomes a directory name directly under the workspace, so it holds only letters,
 * digits, `-` and `_` and never starts with a dash: no separator, no `..`, no space and nothing a
 * shell would split. Every place that turns a kit name, kit-ref target or extension into a
 * workspace path checks it here, so all of them refuse the same names with the same message.
 *
 * @return [name], unchanged
 * @throws IllegalArgumentException naming the value when it is not a kit name
 */
fun requireKitName(name: String): String {
    require(Constants.Kit.NAME_PATTERN.matches(name)) {
        "Invalid kit name '$name': use letters, digits, hyphens or underscores, and start with a letter or digit"
    }
    return name
}

/**
 * True when [listing], the names in the workspace directory, holds [name] exactly, case included.
 * A case-insensitive file system opens `kafka` for `KAFKA`, so a name is matched against the
 * listing and never by opening the path.
 */
fun listsExactly(
    listing: Collection<String>,
    name: String,
): Boolean = name in listing

/**
 * The check for the name of a kit being installed or resolved as an installed kit-ref target:
 * [requireKitName], not a reserved datastore name ([ReservedDatastore]) in any case, and a DNS-1123
 * label of at most [Constants.Kit.INSTANCE_NAME_MAX_LENGTH] characters, because kits name K8s
 * objects and Helm releases after the instance. A case-insensitive file system would open a
 * `Cassandra` directory for `cassandra`, so `Cassandra` and `OPENSEARCH` are refused as reserved.
 *
 * `cleanup --kit`, `kit uninstall` and `platform create-pvs` use the plain [requireKitName], so
 * `cleanup --kit cassandra` still removes the built-in Cassandra's data, and a directory an older
 * release installed under a name that is not a DNS label is still removable.
 *
 * @return [name], unchanged
 * @throws IllegalArgumentException naming the value when it is not a kit name, is reserved or is not a DNS label
 */
fun requireInstallableKitName(name: String): String {
    requireKitName(name)
    require(ReservedDatastore.entries.none { it.wireName.equals(name, ignoreCase = true) }) {
        "Invalid kit name '$name': reserved for the cluster's built-in datastore"
    }
    require(Constants.Kit.INSTANCE_NAME_PATTERN.matches(name) && name.length <= Constants.Kit.INSTANCE_NAME_MAX_LENGTH) {
        "Invalid kit name '$name': a kit instance name names Kubernetes objects and a Helm release, so use lowercase " +
            "letters, digits and '-', start with a letter, end with a letter or digit, and keep it to " +
            "${Constants.Kit.INSTANCE_NAME_MAX_LENGTH} characters. " +
            (dnsLabelFor(name)?.let { "Rename it, for example to '$it'" } ?: "Rename it")
    }
    return name
}

/**
 * A name close to [name] that [requireInstallableKitName] accepts, for the rename hint: lowercase,
 * every other character as `-`, no leading character that is not a letter, cut to the length limit,
 * and no trailing `-`. Null when nothing usable is left, or when the result is a reserved name.
 */
private fun dnsLabelFor(name: String): String? =
    name
        .lowercase()
        .replace(Regex("[^a-z0-9-]"), "-")
        .trimStart { !it.isLetter() }
        .take(Constants.Kit.INSTANCE_NAME_MAX_LENGTH)
        .trimEnd('-')
        .takeIf { candidate ->
            Constants.Kit.INSTANCE_NAME_PATTERN.matches(candidate) &&
                ReservedDatastore.entries.none { it.wireName == candidate }
        }
