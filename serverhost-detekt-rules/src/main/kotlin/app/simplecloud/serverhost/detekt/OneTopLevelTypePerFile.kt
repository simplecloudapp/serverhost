package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile

/**
 * Style guide: don't use multiple classes in one file. Nested types are allowed.
 */
class OneTopLevelTypePerFile(config: Config) :
    Rule(
        config,
        "A file must declare at most one top-level class, interface or object.",
    ) {

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val topLevelTypes = file.declarations.filterIsInstance<KtClassOrObject>()
        val typesAfterTheFirst = topLevelTypes.drop(1)
        for (type in typesAfterTheFirst) {
            report(Finding(Entity.atName(type), "Move `${type.name}` into its own file."))
        }
    }
}
