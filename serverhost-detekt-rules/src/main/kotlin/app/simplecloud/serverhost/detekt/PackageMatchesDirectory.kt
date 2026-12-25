package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtFile
import kotlin.io.path.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Style guide: the package boundaries select files by path, so a file's package is exactly its directory below the
 * source root `src/main/kotlin` (or `src/main/java`): `src/main/kotlin/app/server/Server.kt` declares
 * `package app.server`. Unlike detekt's `InvalidPackageDeclaration`, which only compares the end of the path,
 * `package server` in `src/main/kotlin/app/server/` is reported. A file outside these source roots is reported too:
 * the main sources detektMain checks live there. A file directly in the source root has no package to match; see
 * `MissingPackageDeclaration`.
 */
class PackageMatchesDirectory(config: Config) :
    Rule(config, "A file's package must be its directory below src/main/kotlin.") {

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val path = Path(file.virtualFilePath).invariantSeparatorsPathString
        val root = sourceRoots.firstOrNull { "/$it/" in path }
        val declared = file.packageFqName.asString()
        val message = when (root) {
            null -> "Keep main sources in src/main/kotlin, where the package boundaries expect them."

            else -> {
                val expected = path.substringAfterLast("/$root/").substringBeforeLast('/', "").replace('/', '.')
                when (declared) {
                    expected -> null
                    else -> "Declare `package $expected` to match the directory."
                }
            }
        }
        when (message) {
            null -> Unit
            else -> report(Finding(Entity.atPackageOrFirstDecl(file), message))
        }
    }

    private companion object {
        val sourceRoots = listOf("src/main/kotlin", "src/main/java")
    }
}
