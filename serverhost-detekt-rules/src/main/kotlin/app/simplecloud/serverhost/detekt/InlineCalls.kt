package app.simplecloud.serverhost.detekt

import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Whether [call] is an inline function that takes [argument] as an inline parameter (neither `noinline` nor
 * `crossinline`), so it can only call it while it runs: `items.map(::format)`. Needs type resolution; an unresolved
 * call doesn't count.
 */
internal fun runsImmediately(call: KtCallExpression, argument: KtExpression): Boolean = analyze(call) {
    val functionCall = call.resolveToCall()?.singleFunctionCallOrNull()
    val function = functionCall?.symbol as? KaNamedFunctionSymbol
    val parameter = functionCall?.valueArgumentMapping?.get(argument)?.symbol
    function != null && function.isInline && parameter != null && !parameter.isNoinline && !parameter.isCrossinline
}
