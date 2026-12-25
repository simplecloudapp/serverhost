package app.simplecloud.serverhost.workflows

import org.spongepowered.configurate.ConfigurationNode

/**
 * Reads a section that [Workflows] adds to the context of every workflow execution, such as `secrets` for
 * `{{ secrets.<key> }}`. It exists so that the runtime can expose values the workflows module knows nothing about,
 * read again for each execution so that they are current.
 *
 * If [read] throws, the failure is logged and the workflow runs without the section: a controller outage must not
 * fail every server start, and the runtime's network secrets answer from a refreshing cache with the last known values
 * anyway.
 */
fun interface ContextSectionSource {

    /** The current content of the section. */
    fun read(): ConfigurationNode
}
