package com.rustyrazorblade.easydblab.common

import java.io.File

/**
 * What the process was started with: its environment, the directory it was started in (the
 * workspace) and the user's home directory.
 *
 * @property environment every environment variable of the process
 * @property startDirectory the absolute directory the CLI was started in
 * @property homeDirectory the user's home directory, which holds `.easy-db-lab` by default
 */
data class StartupInputs(
    val environment: ProcessEnvironment,
    val startDirectory: File,
    val homeDirectory: File,
) {
    companion object {
        /** The inputs of this process. The one read of `user.dir` in the tool, and the one `System.getenv()` `Main` passes on. */
        fun fromProcess(): StartupInputs =
            StartupInputs(
                ProcessEnvironment(System.getenv()),
                File(System.getProperty("user.dir")).absoluteFile,
                File(System.getProperty("user.home")),
            )
    }
}

/**
 * The profile and directories a process starts with, resolved once before the Koin graph is built.
 *
 * It prints nothing: `Main` prints a [Refused] message and exits, and builds the graph from a
 * [Ready]. It reads the user directory from `EASY_DB_LAB_USER_DIR` in the given environment, else
 * `<home>/.easy-db-lab`, then `state.local.json` in the start directory and `default-profile` in the
 * user directory, and calls [ProfileResolver].
 */
sealed interface StartupProfile {
    /**
     * The process may start.
     *
     * @property startDirectory the workspace
     * @property userDirectory the easy-db-lab user directory
     * @property environment the process environment, the one value the graph binds
     * @property profile the active profile
     */
    data class Ready(
        val startDirectory: File,
        val userDirectory: File,
        val environment: ProcessEnvironment,
        val profile: ActiveProfile,
    ) : StartupProfile

    /** The process must not start; [message] is one line with the source, the rule and the remedy. */
    data class Refused(
        val message: String,
    ) : StartupProfile

    companion object {
        /** Resolves the profile from [setupName], the `--name` of `profile setup` or null, and [inputs]. */
        fun resolve(
            setupName: String?,
            inputs: StartupInputs,
        ): StartupProfile {
            val userDirectory = userDirectory(inputs)
            val sources =
                ProfileResolver.Sources(
                    commandOption = setupName,
                    environmentValue = inputs.environment[Constants.Environment.PROFILE],
                    workspace = WorkspaceLocalStateFile(inputs.startDirectory).read(),
                    accountDefault = AccountDefaultProfile(userDirectory).read(),
                )
            return when (val resolution = ProfileResolver.resolve(sources)) {
                is ProfileResolver.Resolution.Resolved ->
                    Ready(
                        inputs.startDirectory,
                        userDirectory,
                        inputs.environment,
                        resolution.profile,
                    )
                is ProfileResolver.Resolution.Refused -> Refused(resolution.message)
            }
        }

        /**
         * `EASY_DB_LAB_USER_DIR` from [inputs] (empty is unset; a relative value resolves against the start
         * directory), else [Constants.ConfigPaths.USER_DIR_NAME] under the home directory.
         */
        private fun userDirectory(inputs: StartupInputs): File =
            inputs.environment[Constants.Environment.USER_DIR]?.ifEmpty { null }?.let(inputs.startDirectory::resolve)
                ?: File(inputs.homeDirectory, Constants.ConfigPaths.USER_DIR_NAME)
    }
}
