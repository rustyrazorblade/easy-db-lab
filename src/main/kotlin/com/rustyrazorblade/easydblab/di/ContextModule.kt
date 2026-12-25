package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader
import com.rustyrazorblade.easydblab.providers.ssh.DefaultSSHConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.SSHConfiguration
import org.koin.dsl.module
import java.io.File

/**
 * Koin module for the process's context: the [Context] over the start directory and the user
 * directory, with the profile that [StartupProfile.resolve] chose before Koin started.
 *
 * [ready] carries the one profile the process uses for its whole life, the REPL included: the
 * [ActiveProfile] is bound once, and the [ProcessEnvironment] that resolved it is the one the
 * preview gate reads. The profile files themselves ([WorkspaceLocalStateFile],
 * [AccountDefaultProfile], [ProfileFileCheck]) are bound as readers that read the disk at each call.
 *
 * It binds the [ProfileStore] and [ProfileAccess], never a profile value: a value bound once would
 * miss a key pair or bucket a command saves later. The store reads every destination from the
 * [TargetPlugins] registry, and the composition supplies the earlier file's reader, so the store
 * itself names no destination type.
 */
fun contextModule(ready: StartupProfile.Ready) =
    module {
        includes(targetPluginsModule)

        single { ready.environment }
        single { ready.profile }
        single { PreviewDestinations(get(), get(), get()) }

        single {
            Context(
                ready.userDirectory,
                workingDirectory = ready.startDirectory,
                activeProfile = ready.profile,
            )
        }

        single { ProfileStore(get<Context>().profileDir, get<TargetPlugins>().serializers, LegacyAwsProfileReader()) }

        single {
            SavedProfiles(
                File(get<Context>().easyDbLabUserDirectory, Constants.ConfigPaths.PROFILES_DIR),
                get<TargetPlugins>().serializers,
                LegacyAwsProfileReader(),
            )
        }

        single { ProfileFileCheck(get<Context>().workingDirectory, get<Context>().easyDbLabUserDirectory) }
        single { WorkspaceLocalStateFile(get<Context>().workingDirectory) }
        single { AccountDefaultProfile(get<Context>().easyDbLabUserDirectory) }

        // Reads the saved profile at each call
        single<ProfileAccess> {
            val store = get<ProfileStore>()
            ProfileAccess { store.load() }
        }

        single<SSHConfiguration> { DefaultSSHConfiguration(keyPath = get<ProfileStore>().sshKeyPath) }
    }
