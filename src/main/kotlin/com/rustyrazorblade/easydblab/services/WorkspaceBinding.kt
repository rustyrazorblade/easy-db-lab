package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.ProfileSourceProblem
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import java.io.File
import java.nio.file.FileAlreadyExistsException

/**
 * The one owner of the rule that binds a workspace to its profile.
 *
 * A directory is bound when its `state.local.json` names a profile. `init`, `profile use <name>` and
 * a VPC restore bind an unbound directory; nothing replaces a binding, and only `clean` removes one.
 * A directory that holds a `state.json` and no binding is refused, because its cluster was set up
 * with a profile this process cannot know. After startup this is the only reader of `state.local.json`.
 *
 * @param eventBus emits the refusals and [Event.Setup.WorkspaceBound]
 * @param localState the binding file
 * @param clusterStateManager tells whether the directory holds a cluster (`exists()` only)
 * @param savedProfiles the saved names a refusal beside a `state.json` lists, the only clue to the
 *   profile the binding must be restored with
 */
class WorkspaceBinding(
    private val eventBus: EventBus,
    private val localState: WorkspaceLocalStateFile,
    private val clusterStateManager: ClusterStateManager,
    private val savedProfiles: SavedProfiles,
) {
    /** The workspace directory this binding is for. */
    val directory: File get() = localState.workspace

    /** The directory's binding, read once, and whether it holds a `state.json`. */
    fun state(): WorkspaceState {
        val holdsCluster = clusterStateManager.exists()
        val binding =
            when (val read = localState.read()) {
                StoredProfileName.Absent -> Binding.Unbound
                is StoredProfileName.Found -> Binding.Bound(read.name)
                is StoredProfileName.Unreadable ->
                    Binding.Unreadable(
                        ProfileSourceProblem(
                            ProfileSource.WORKSPACE,
                            read.file,
                            read.reason,
                            holdsCluster,
                            savedNamesIf(holdsCluster),
                        ),
                    )
            }
        return WorkspaceState(binding, holdsCluster)
    }

    /**
     * Refuses unless the directory may run as [name]: bound to it, or unbound with no cluster.
     *
     * @param source what chose [name], shown in the refusal; null for `profile use`
     * @return whether the directory holds a `state.json`
     * @throws CommandFailedException after it emits the refusal
     */
    fun requireBoundTo(
        name: String,
        source: ProfileSource?,
    ): Boolean {
        val state = state()
        when (val binding = state.binding) {
            is Binding.Bound -> if (binding.name != name) refuseOther(binding.name, name, source, state.holdsCluster)
            is Binding.Unreadable -> eventBus.refuseUnreadableProfileFile(binding.problem)
            Binding.Unbound -> if (state.holdsCluster) refuseMissing()
        }
        return state.holdsCluster
    }

    /**
     * Binds an unbound directory that holds no cluster to [name]; any other directory must already
     * be bound to it.
     *
     * @return true when this call wrote the binding
     * @throws CommandFailedException when the directory is bound to another profile, or cannot be bound
     */
    fun bind(
        name: String,
        source: ProfileSource?,
    ): Boolean {
        val state = state()
        if (state.binding != Binding.Unbound || state.holdsCluster) {
            requireBoundTo(name, source)
            return false
        }
        try {
            localState.bind(name)
        } catch (_: FileAlreadyExistsException) {
            // Another process bound the directory after the read: judge the binding that won.
            requireBoundTo(name, source)
            return false
        }
        eventBus.emit(Event.Setup.WorkspaceBound(directory.absolutePath, name, source))
        return true
    }

    private fun refuseOther(
        bound: String,
        requested: String,
        source: ProfileSource?,
        holdsCluster: Boolean,
    ): Nothing {
        val refused =
            Event.Setup.WorkspaceBindingRefused(directory.absolutePath, bound, requested, source, holdsCluster)
        eventBus.emit(refused)
        throw CommandFailedException(refused.toDisplayString())
    }

    /** The refusal of a `state.json` with no binding beside it, which `profile show` also prints. */
    fun missingBinding(): Event.Setup.WorkspaceProfileMissing =
        Event.Setup.WorkspaceProfileMissing(localState.displayFile.absolutePath, savedProfiles.names())

    private fun refuseMissing(): Nothing {
        val missing = missingBinding()
        eventBus.emit(missing)
        throw CommandFailedException(missing.toDisplayString())
    }

    private fun savedNamesIf(holdsCluster: Boolean): List<String> = if (holdsCluster) savedProfiles.names() else emptyList()
}

/** A directory's binding and whether it holds a `state.json`, read together by [WorkspaceBinding.state]. */
data class WorkspaceState(
    val binding: Binding,
    val holdsCluster: Boolean,
)

/** What a directory's `state.local.json` says. */
sealed interface Binding {
    /** No `state.local.json`. */
    data object Unbound : Binding

    /** The file names [name]. */
    data class Bound(
        val name: String,
    ) : Binding

    /** The file exists and cannot be read; [problem] names it and its remedy. */
    data class Unreadable(
        val problem: ProfileSourceProblem,
    ) : Binding
}
