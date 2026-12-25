package app.simplecloud.serverhost.workflows.repository

import java.nio.file.Path

/**
 * The id a workflow is run by: its [namespace] and its [fileName] without `.yml`, joined by `/`. For example
 * `internal/setup` names `internal/setup.yml`, and `setup` names `setup.yml` in the workflows directory itself.
 * Users' workflow files and the controller name workflows by this id, so [fromRelativePath] must keep deriving it the
 * same way.
 */
internal data class WorkflowId(val namespace: String, val fileName: String) {

    companion object {

        /** Splits [id] once, at its last `/`. An id without `/` has the namespace "". */
        fun parse(id: String): WorkflowId {
            val namespace = id.substringBeforeLast('/', missingDelimiterValue = "")
            val fileName = id.substringAfterLast('/')
            return WorkflowId(namespace, fileName)
        }

        /**
         * The id of the workflow file at [relativePath] below the workflows directory. The namespace is the path of
         * the file's directories, starting at the last directory name that occurs more than once in it. Without a
         * repeated name it is the whole path: `test/lifecycle/setup/start.yml` has the namespace
         * `test/lifecycle/setup`, but `a/b/a/c/start.yml` has the namespace `a/c`.
         */
        fun fromRelativePath(relativePath: Path): WorkflowId {
            val names = relativePath.map { name -> name.toString() }
            val directoryNames = names.dropLast(1)
            val namespace = namespaceOf(directoryNames)
            val fileName = names.last().removeSuffix(".yml")
            return WorkflowId(namespace, fileName)
        }

        private fun namespaceOf(directoryNames: List<String>): String {
            val namespaceStart = findLastRepeatedNameIndex(directoryNames)
            val namespaceNames = when {
                namespaceStart < 0 -> directoryNames
                else -> directoryNames.drop(namespaceStart)
            }
            return namespaceNames.joinToString("/")
        }

        // The index of the last name in [names] that occurs more than once, or -1 if none does.
        private fun findLastRepeatedNameIndex(names: List<String>): Int {
            val occurrences = names.groupingBy { name -> name }.eachCount()
            return names.indexOfLast { name -> occurrences.getValue(name) > 1 }
        }
    }
}
