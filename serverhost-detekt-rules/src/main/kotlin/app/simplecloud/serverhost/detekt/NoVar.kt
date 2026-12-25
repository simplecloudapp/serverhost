package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Style guide: use immutable values. Covers properties, constructor properties, local variables and destructuring
 * declarations. State that really has to change lives in an atomic or a concurrent collection holding immutable
 * values.
 */
class NoVar(config: Config) : Rule(config, "Prefer immutable `val` over `var`.") {

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        when {
            !property.isVar -> Unit
            else -> report(Finding(Entity.atName(property), "Replace `var ${property.name}` with an immutable `val`."))
        }
    }

    override fun visitParameter(parameter: KtParameter) {
        super.visitParameter(parameter)
        when {
            parameter.isMutable ->
                report(Finding(Entity.atName(parameter), "Replace `var ${parameter.name}` with an immutable `val`."))

            else -> Unit
        }
    }

    override fun visitDestructuringDeclaration(declaration: KtDestructuringDeclaration) {
        super.visitDestructuringDeclaration(declaration)
        when {
            !declaration.isVar -> Unit
            else -> report(Finding(Entity.from(declaration), "Replace `var (...)` with an immutable `val (...)`."))
        }
    }
}
