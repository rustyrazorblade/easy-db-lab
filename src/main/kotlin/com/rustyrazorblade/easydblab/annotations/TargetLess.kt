package com.rustyrazorblade.easydblab.annotations

/**
 * Marks a command that never reads the workspace's target: `clean`, `version`, `help`, the
 * `profile` commands, `socks stop` and `kit list`.
 *
 * `CommandExecutor` runs the workspace/profile check (`WorkspaceTargetCheck`) before every other
 * command. A marked command skips it, so a workspace from another profile, or a `state.json` that
 * names a target type this version does not register, never blocks it: `clean` can always remove
 * such a workspace. A marked top-level command also skips the `EASY_DB_LAB_RESTORE_VPC` restore,
 * which reads and writes the target: the next command that is not target-less restores.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class TargetLess
