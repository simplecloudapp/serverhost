package app.simplecloud.serverhost.workflows.executor

/** The variable at the dot-separated [path], the node a `{{ vars.<path> }}` template reads, or null if it is missing. */
internal fun WorkflowContext.readVariable(path: String): String? {
    val segments = listOf("vars") + path.split(".")
    return getContextNode().node(segments).string
}
