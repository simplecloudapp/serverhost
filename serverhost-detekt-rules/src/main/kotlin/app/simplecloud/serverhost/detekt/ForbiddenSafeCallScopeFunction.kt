package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Style guide: don't use things like `?.let {}`, `?.apply`, `?.takeIf`.
 *
 * "Things like" them are the scope functions (`let`, `run`, `also`, `apply`, `takeIf`, `takeUnless`), `runCatching`
 * (a `run` that also catches) and `ifEmpty`/`ifBlank` (a fallback like `takeIf`): each hides how null is handled.
 * Other functions that take a lambda (`?.forEach {}`, `?.use {}`) operate on the value and are fine.
 *
 * The scope functions take exactly one argument, a function. Without type information a call counts when it passes
 * exactly one argument that may be a function: a lambda (also parenthesized, named, labeled or annotated), a function
 * reference or a variable (`a?.let(block)`). Literal arguments don't count, so `runnable?.run()` and
 * `function?.apply("x")` on Java functional interfaces are not reported. The name is compared without backticks, so
 * ``a?.`let` {}`` counts too.
 * Findings point at the receiver.
 */
class ForbiddenSafeCallScopeFunction(config: Config) :
    Rule(
        config,
        "Safe-call scope functions such as `?.let {}` hide null handling. Handle the null case explicitly with `when`.",
    ) {

    override fun visitSafeQualifiedExpression(expression: KtSafeQualifiedExpression) {
        super.visitSafeQualifiedExpression(expression)
        val call = expression.selectorExpression as? KtCallExpression ?: return
        val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
        when {
            name in FUNCTIONS && passesFunction(call) -> report(
                Finding(
                    Entity.from(expression.receiverExpression),
                    "Avoid `?.$name {}`. Handle the null case explicitly with `when`.",
                ),
            )

            else -> Unit
        }
    }

    private fun passesFunction(call: KtCallExpression): Boolean {
        val argument = call.valueArguments.singleOrNull()?.getArgumentExpression() ?: return false
        return when (KtPsiUtil.safeDeparenthesize(argument)) {
            is KtConstantExpression, is KtStringTemplateExpression -> false
            else -> true
        }
    }

    private companion object {
        val FUNCTIONS =
            setOf("let", "apply", "also", "run", "takeIf", "takeUnless", "runCatching", "ifEmpty", "ifBlank")
    }
}
