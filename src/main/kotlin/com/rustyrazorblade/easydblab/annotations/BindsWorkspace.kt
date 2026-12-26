package com.rustyrazorblade.easydblab.annotations

/**
 * Marks a command that binds an unbound workspace to the active profile before it runs: `init`.
 *
 * `CommandExecutor` binds the directory after picocli has parsed the command and the workspace
 * check has passed, and before the profile setup gate, which exits after a setup. Binding there,
 * keyed on the parsed command's class, means a command line that fails its parse binds nothing and
 * a setup that `init` triggers keeps the binding. It is a marker, not a type check, because
 * `services` must not depend on `commands`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class BindsWorkspace
