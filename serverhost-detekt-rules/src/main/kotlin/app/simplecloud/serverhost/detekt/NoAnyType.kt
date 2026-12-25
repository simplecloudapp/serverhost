package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtTypeConstraint
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

/**
 * Style guide: avoid `Any` and `Any?`. Allowed are generic upper bounds (`<T : Any>`) and the parameter of an
 * `equals` override, whose signature is fixed by Kotlin.
 *
 * `java.lang.Object` (also as plain `Object`, which Kotlin imports by default, unless the file imports another
 * `Object`) counts as `Any`, and so does an import alias of either; the aliasing import is reported too. The type is
 * matched on its PSI, so parentheses (`(Any)?`) and annotations (`@Ann Any`) don't hide it.
 */
class NoAnyType(config: Config) : Rule(config, "Avoid `Any` and `Any?`; use a concrete or generic type.") {

    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        when {
            importDirective.aliasName != null && importDirective.importedFqName?.asString() in anyClasses ->
                report(Finding(Entity.from(importDirective), "Don't alias `Any`; use a concrete type instead."))

            else -> Unit
        }
    }

    override fun visitTypeReference(typeReference: KtTypeReference) {
        super.visitTypeReference(typeReference)
        val isUpperBound = typeReference.parent is KtTypeParameter || typeReference.parent is KtTypeConstraint
        val names = anyNames(typeReference.containingKtFile)
        when {
            isAny(typeReference.typeElement, names) && !isUpperBound && !isEqualsOverrideParameter(typeReference) ->
                report(Finding(Entity.from(typeReference), "Replace `${typeReference.text}` with a concrete type."))

            else -> Unit
        }
    }

    private fun isAny(type: KtTypeElement?, names: Set<String>): Boolean = when (type) {
        is KtNullableType -> isAny(type.innerType, names)

        is KtUserType ->
            type.typeArguments.isEmpty() &&
                listOfNotNull(type.qualifier?.text, type.referencedName).joinToString(".") in names

        else -> false
    }

    // How `Any` can be written in this file.
    private fun anyNames(file: KtFile): Set<String> {
        val imports = file.importDirectives
        val aliases = imports
            .filter { it.importedFqName?.asString() in anyClasses }
            .mapNotNull { it.aliasName }
        val otherObject = imports.any {
            it.importedName?.asString() == "Object" && it.importedFqName?.asString() != "java.lang.Object"
        }
        val plainObject = when {
            otherObject -> emptyList()
            else -> listOf("Object")
        }
        return anyClasses + "Any" + plainObject + aliases
    }

    private fun isEqualsOverrideParameter(typeReference: KtTypeReference): Boolean {
        val parameter = typeReference.parent as? KtParameter ?: return false
        val function = parameter.parent?.parent as? KtNamedFunction ?: return false
        return function.name == "equals" && function.hasModifier(KtTokens.OVERRIDE_KEYWORD)
    }

    private companion object {
        val anyClasses = setOf("kotlin.Any", "java.lang.Object")
    }
}
