package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Style guide: avoid `Any` and `Any?`, also where Kotlin infers it.
 *
 * Reports properties, local variables and expression-body functions without a declared type whose inferred type is
 * `Any`/`Any?` (also Java's `Object`, `Any!`) or has it as a type argument, e.g. `val items = listOf(1, "a")`
 * (`List<Any>`), `val lock = Any()` or a `when` whose branches have unrelated types. Declared types are checked by
 * [NoAnyType]. Needs type resolution (`detektMain`).
 *
 * The type is taken as Kotlin infers it, not approximated: for local variables Kotlin keeps an intersection of
 * unrelated types (`listOf(1, "a")` is a `List<Comparable<*> & Serializable>` there), which is not reported, so a
 * smart cast is never mistaken for `Any`.
 */
class NoInferredAnyType(config: Config) :
    Rule(config, "Avoid inferred `Any`; give the declaration a concrete type."),
    RequiresAnalysisApi {

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        reportInferredAny(property)
    }

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        when {
            function.hasBlockBody() -> Unit
            else -> reportInferredAny(function)
        }
    }

    private fun reportInferredAny(declaration: KtCallableDeclaration) {
        val inferred = when (declaration.typeReference) {
            null -> analyze(declaration) { containsAny(declaration.returnType) }
            else -> false
        }
        when {
            inferred -> report(
                Finding(
                    Entity.atName(declaration),
                    "`${declaration.name}` is inferred as `Any`; declare a concrete type.",
                ),
            )

            else -> Unit
        }
    }

    private fun containsAny(type: KaType): Boolean = when (type) {
        is KaFlexibleType -> containsAny(type.lowerBound)

        is KaClassType -> type.classId == StandardClassIds.Any || type.typeArguments.any { argument ->
            val argumentType = argument.type
            argumentType != null && containsAny(argumentType)
        }

        else -> false
    }
}
