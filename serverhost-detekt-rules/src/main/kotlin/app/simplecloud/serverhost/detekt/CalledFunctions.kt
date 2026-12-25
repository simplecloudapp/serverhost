package app.simplecloud.serverhost.detekt

import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtElement

/**
 * Whether [element], a call of the function [name] or a reference to it, is one of [functions]: an entry is a simple
 * name, or a fully qualified one (`java.nio.file.Files.copy`) that [element] must resolve to. Resolving needs type
 * resolution; an unresolved element matches only simple names.
 */
internal fun callsOneOf(element: KtElement, name: String, functions: List<String>): Boolean =
    name in functions || (functions.any { it.endsWith(".$name") } && calledFunction(element) in functions)

// The fully qualified name of the function a call runs or a callable reference refers to, or null.
private fun calledFunction(element: KtElement): String? = analyze(element) {
    val symbol = when (element) {
        is KtCallExpression -> element.resolveToCall()?.singleFunctionCallOrNull()?.symbol
        is KtCallableReferenceExpression -> element.callableReference.mainReference.resolveToSymbol()
        else -> null
    }
    (symbol as? KaCallableSymbol)?.callableId?.asSingleFqName()?.asString()
}
