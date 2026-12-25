package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.runtime.SERVER_INTERNAL_DIRECTORY
import app.simplecloud.serverhost.shared.files.replaceAtomically
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Reads and writes the private, server-local secret manifest. */
internal object SecretFileManifestStore {
    val relativePath: Path = Path.of(SERVER_INTERNAL_DIRECTORY, "secrets", "manifest.yml")

    // Releases before environment variables only discovered `{{ secrets.* }}` placeholders, so their manifests can miss
    // files that hold only `{{ env.* }}` ones. Their manifests lack this flag, which makes the next materialization
    // scan the server directory once.
    private const val ENVIRONMENT_VARIABLES_DISCOVERED = "environment-variables-indexed"

    private const val SUPPORTED_VERSION = 1

    fun exists(serverDirectory: Path): Boolean =
        Files.exists(serverDirectory.resolve(relativePath), LinkOption.NOFOLLOW_LINKS)

    fun load(serverDirectory: Path): SecretFileManifest {
        val manifestPath = serverDirectory.resolve(relativePath)
        if (!Files.exists(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
            return SecretFileManifest()
        }
        SecretFilePathPolicy.requireSafeExisting(serverDirectory, manifestPath)
        require(Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
            "Secret manifest is not a regular file: $manifestPath"
        }

        val root = YamlConfigurationLoader.builder().path(manifestPath).build().load()
        val version = root.node("version").int
        require(version == SUPPORTED_VERSION) {
            "Unsupported secret manifest version $version; expected $SUPPORTED_VERSION"
        }

        val discoveryRequested = root.node("discovery-required").getBoolean(false)
        val environmentVariablesDiscovered = root.node(ENVIRONMENT_VARIABLES_DISCOVERED).getBoolean(false)
        return SecretFileManifest(
            files = readRecords(root.node("files"), "Secret manifest files"),
            recordsBeforeWrite = readRecords(root.node("previous-files"), "Secret manifest records before a write"),
            discoveryRequired = discoveryRequested || !environmentVariablesDiscovered,
        )
    }

    fun save(serverDirectory: Path, manifest: SecretFileManifest) {
        val manifestPath = serverDirectory.resolve(relativePath)
        SecretFilePathPolicy.ensureSafeDirectory(serverDirectory, manifestPath.parent)
        val temporaryFile = Files.createTempFile(manifestPath.parent, ".manifest-", ".yml.tmp")
        try {
            val loader = YamlConfigurationLoader.builder().path(temporaryFile).build()
            val root = loader.createNode()
            root.node("version").set(SUPPORTED_VERSION)
            root.node(ENVIRONMENT_VARIABLES_DISCOVERED).set(true)
            writeRecords(root.node("files"), manifest.files)
            if (manifest.discoveryRequired) {
                root.node("discovery-required").set(true)
            }
            if (manifest.recordsBeforeWrite.isNotEmpty()) {
                writeRecords(root.node("previous-files"), manifest.recordsBeforeWrite)
            }
            loader.save(root)
            replaceAtomically(temporaryFile, manifestPath)
        } finally {
            Files.deleteIfExists(temporaryFile)
        }
    }

    fun findServerDirectory(file: Path): Path? {
        val normalizedPath = file.toAbsolutePath().normalize()
        val start = when {
            Files.isDirectory(normalizedPath, LinkOption.NOFOLLOW_LINKS) -> normalizedPath
            else -> normalizedPath.parent
        }
        return generateSequence(start, Path::getParent).firstOrNull(::exists)
    }

    private fun readRecord(node: ConfigurationNode): SecretFileRecord {
        val occurrenceNodes = node.node("occurrences").childrenList()
        val exactOccurrences = occurrenceNodes.map { occurrence -> readOccurrence(occurrence) }
        val valueNodes = node.node("values").childrenList()
        val valueBindings = valueNodes.map { value -> SecretValueBindingNodes.read(value) }
        return SecretFileRecord(
            materializedContentSha256 = node.node("materialized-content-sha256").string,
            exactOccurrences = exactOccurrences,
            exactOccurrencesSemanticallyBound = node.node("occurrences-semantically-bound").getBoolean(false),
            valueBindings = valueBindings,
        )
    }

    private fun readOccurrence(node: ConfigurationNode): SecretExactOccurrence {
        val occurrence = SecretExactOccurrence(
            secretKey = requireNotNull(node.node("secret").string) { "Secret occurrence key must be a string" },
            placeholder = requireNotNull(node.node("placeholder").string) {
                "Secret occurrence placeholder must be a string"
            },
            start = node.node("start").int,
            end = node.node("end").int,
            materializedValueSha256 = requireNotNull(node.node("materialized-value-sha256").string) {
                "Secret occurrence fingerprint must be a string"
            },
        )
        require(occurrence.start >= 0 && occurrence.end >= occurrence.start) { "Secret occurrence range is invalid" }
        return occurrence
    }

    private fun readRecords(node: ConfigurationNode, description: String): Map<Path, SecretFileRecord> {
        if (node.isNull) return emptyMap()
        require(node.isList) { "$description must be a list" }
        val recordNodes = node.childrenList()
        val paths = recordNodes.map { recordNode -> readRecordPath(recordNode) }
        val duplicatePath = findFirstDuplicate(paths)
        require(duplicatePath == null) { "$description contains duplicate path: $duplicatePath" }
        val records = recordNodes.map { recordNode -> readRecord(recordNode) }
        return paths.zip(records).toMap()
    }

    private fun readRecordPath(recordNode: ConfigurationNode): Path {
        val configuredPath = requireNotNull(recordNode.node("path").string) { "Secret binding path must be a string" }
        return SecretFilePathPolicy.validateRelative(configuredPath)
    }

    private fun findFirstDuplicate(paths: List<Path>): Path? {
        val countsByPath = paths.groupingBy { path -> path }.eachCount()
        return paths.firstOrNull { path -> countsByPath.getValue(path) > 1 }
    }

    private fun writeRecord(node: ConfigurationNode, path: Path, record: SecretFileRecord) {
        node.node("path").set(path.toString())
        val materializedContentSha256 = record.materializedContentSha256
        if (materializedContentSha256 != null) {
            node.node("materialized-content-sha256").set(materializedContentSha256)
        }
        if (record.exactOccurrencesSemanticallyBound) {
            node.node("occurrences-semantically-bound").set(true)
        }
        record.exactOccurrences.forEachIndexed { index, occurrence ->
            val occurrenceNode = node.node("occurrences", index)
            occurrenceNode.node("secret").set(occurrence.secretKey)
            occurrenceNode.node("placeholder").set(occurrence.placeholder)
            occurrenceNode.node("start").set(occurrence.start)
            occurrenceNode.node("end").set(occurrence.end)
            occurrenceNode.node("materialized-value-sha256").set(occurrence.materializedValueSha256)
        }
        record.valueBindings.forEachIndexed { index, binding ->
            SecretValueBindingNodes.write(node.node("values", index), binding)
        }
    }

    private fun writeRecords(node: ConfigurationNode, records: Map<Path, SecretFileRecord>) {
        if (records.isEmpty()) {
            node.setList(String::class.java, emptyList())
            return
        }
        records.entries
            .sortedBy { it.key.toString() }
            .forEachIndexed { index, (path, record) -> writeRecord(node.node(index), path, record) }
    }
}
