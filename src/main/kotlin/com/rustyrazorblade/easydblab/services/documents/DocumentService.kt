package com.rustyrazorblade.easydblab.services.documents

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.ObservabilityStore
import com.rustyrazorblade.easydblab.services.ObjectStore
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * `report upload` found files that break the document rule; nothing was uploaded.
 *
 * @property rejected Every refused file and why.
 */
class DocumentsRejectedException(
    val rejected: List<RejectedDocument>,
) : IllegalArgumentException(
        "Nothing was uploaded. Rejected: " + rejected.joinToString("; ") { "${it.name} ${it.reason}" },
    )

/**
 * An upload stopped at [failed]. The documents in [stored] were uploaded before it, with their HTML
 * copies, but the index was not rebuilt, so they are in the store and not yet in the index; upload again.
 */
class DocumentUploadFailedException(
    val failed: String,
    val stored: List<String>,
    cause: Throwable,
) : IllegalStateException(
        "Uploading $failed failed: ${cause.message}. " +
            (if (stored.isEmpty()) "No document was stored." else "Already stored, not yet in the index: ${stored.joinToString(", ")}.") +
            " Run report upload again.",
        cause,
    )

/**
 * The documents of one upload.
 *
 * @property documents Each uploaded markdown file's name and URI, rendered by the store that holds it.
 * @property indexUri The URI of the test's rebuilt index.
 */
data class UploadedDocuments(
    val documents: List<Pair<String, String>>,
    val indexUri: String,
)

/**
 * The documents an operator uploads: markdown files stored in the cluster's folder in the account bucket,
 * `reports/<tenant>/<name>-<id>/`, each with an HTML copy, and one `index.html` that holds them all
 * for Grafana.
 * It uses the operator's own credentials, so it works before and after `down`.
 */
interface DocumentService {
    /**
     * Stores [files] in the test's folder of [clusterState], each with its HTML copy, and rebuilds the
     * index. A file with the name of a stored document replaces it.
     *
     * @throws DocumentsRejectedException, before anything is uploaded, if any file breaks the rule.
     */
    fun upload(
        clusterState: ClusterState,
        files: List<File>,
    ): UploadedDocuments

    /**
     * Rewrites the index of [clusterState]'s test from every document in its folder, and returns the
     * store's URI for it. The index says "No documents yet" when there are none.
     */
    fun rebuildIndex(clusterState: ClusterState): String
}

/**
 * Default [DocumentService] over the [ObjectStore]. Every HTML page is uploaded from a local
 * `.html` file, so S3 stores it as `text/html`.
 */
class DefaultDocumentService(
    private val objectStore: ObjectStore,
) : DocumentService {
    override fun upload(
        clusterState: ClusterState,
        files: List<File>,
    ): UploadedDocuments {
        val rejected = DocumentNames.rejected(files)
        if (rejected.isNotEmpty()) throw DocumentsRejectedException(rejected)

        val store = ObservabilityStore.from(clusterState)
        val cluster = clusterState.clusterLabelName()
        val uploaded =
            withScratch { scratch ->
                val stored = mutableListOf<Pair<String, ClusterStoragePath>>()
                files.forEach { file ->
                    runCatching {
                        val markdown = store.document(cluster, file.name)
                        objectStore.put(file, markdown)
                        val page = File(scratch, DocumentNames.htmlName(file.name))
                        page.writeText(DocumentIndex.page(DocumentNames.stem(file.name), MarkdownRenderer.toHtml(file.readText())))
                        objectStore.put(page, store.document(cluster, page.name))
                        stored += file.name to markdown
                    }.getOrElse { e -> throw DocumentUploadFailedException(file.name, stored.map { it.first }, e) }
                }
                stored.toList()
            }
        return UploadedDocuments(
            uploaded.map { (name, path) -> name to objectStore.uriOf(path) },
            rebuildIndex(clusterState),
        )
    }

    override fun rebuildIndex(clusterState: ClusterState): String {
        val store = ObservabilityStore.from(clusterState)
        val cluster = clusterState.clusterLabelName()
        val documents =
            objectStore
                .list(store.documentsRoot(cluster), recursive = false)
                .map { it.path }
                .filter { it.getKey().endsWith(DocumentNames.MARKDOWN_SUFFIX) }
                .map { path ->
                    val name = path.getKey().substringAfterLast('/')
                    RenderedDocument(DocumentNames.stem(name), MarkdownRenderer.toHtml(objectStore.get(path).toString(Charsets.UTF_8)))
                }
        val index = store.document(cluster, DocumentNames.INDEX_HTML)
        withScratch { scratch ->
            val page = File(scratch, DocumentNames.INDEX_HTML).also { it.writeText(DocumentIndex.render(documents)) }
            objectStore.put(page, index)
        }
        return objectStore.uriOf(index)
    }

    private fun <T> withScratch(block: (File) -> T): T {
        val scratch = createTempDirectory("easy-db-lab-documents").toFile()
        try {
            return block(scratch)
        } finally {
            scratch.deleteRecursively()
        }
    }
}
