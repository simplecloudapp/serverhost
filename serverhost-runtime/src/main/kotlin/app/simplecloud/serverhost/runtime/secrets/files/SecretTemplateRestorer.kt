package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.runtime.secrets.Sha256

/**
 * Turns the current content of a file back into its template, with placeholders in place of the values that its
 * records locate, so that the planner can resolve the placeholders again with the current values.
 */
internal object SecretTemplateRestorer {

    // The first restoration that works: through the exact occurrences of the record the content was written with,
    // then through the value bindings of any record, else the content as it is.
    fun restore(content: String, records: List<SecretFileRecord>, fallbackRecord: SecretFileRecord): RestoredTemplate {
        val contentFingerprint = Sha256.hex(content)
        val recordOfContent = records.firstOrNull { record -> record.materializedContentSha256 == contentFingerprint }
        return restoreExactly(content, recordOfContent)
            ?: restoreSemantically(content, records, recordOfContent)
            ?: RestoredTemplate(content, recordOfContent ?: fallbackRecord, recordOfContent, restoredExactly = false)
    }

    private fun restoreExactly(content: String, recordOfContent: SecretFileRecord?): RestoredTemplate? {
        if (recordOfContent == null) return null
        val exactTemplate = SecretFileReconciler.restoreExact(content, recordOfContent) ?: return null
        return RestoredTemplate(exactTemplate, recordOfContent, recordOfContent, restoredExactly = true)
    }

    private fun restoreSemantically(
        content: String,
        records: List<SecretFileRecord>,
        recordOfContent: SecretFileRecord?,
    ): RestoredTemplate? = records.firstNotNullOfOrNull { record ->
        restoreSemanticallyWith(content, record, recordOfContent)
    }

    private fun restoreSemanticallyWith(
        content: String,
        record: SecretFileRecord,
        recordOfContent: SecretFileRecord?,
    ): RestoredTemplate? {
        val restoredContent = SecretFileReconciler.restoreSemantic(content, record) ?: return null
        // A record of this content with exact occurrences stays the base, so that its occurrences, which no longer
        // fit, are rejected unless they are semantically bound.
        val recordOfContentHasExactOccurrences =
            recordOfContent != null && recordOfContent.exactOccurrences.isNotEmpty()
        val baseRecord = when {
            recordOfContentHasExactOccurrences -> recordOfContent
            else -> record
        }
        return RestoredTemplate(restoredContent, baseRecord, recordOfContent ?: record, restoredExactly = false)
    }

    data class RestoredTemplate(
        /** The content with placeholders in place of the values that a record located. */
        val content: String,
        /** The record whose layout the file's new record keeps. */
        val baseRecord: SecretFileRecord,
        /** The record that describes how the current content was written, if one does. */
        val recordOfContent: SecretFileRecord?,
        /** Whether the exact occurrences of [baseRecord] still fit the content. */
        val restoredExactly: Boolean,
    )
}
