package app.simplecloud.serverhost.runtime.server.deployment.port

/**
 * Lets a start workflow step (a configurator, for example) ask for the dynamic ports its software needs, so they are
 * allocated for the server like the ports its properties declare. Found in the workflow context under
 * [WORKFLOW_CONTEXT_KEY].
 */
internal fun interface DynamicPortRequirementAllocator {

    /**
     * Allocates the [requirements] (port name to the port to start searching at) that aren't allocated yet, and
     * returns all dynamic ports of the server.
     */
    fun allocate(requirements: Map<String, Int>): Map<String, Int>

    companion object {
        const val WORKFLOW_CONTEXT_KEY = "dynamic-port-requirement-allocator"
    }
}
