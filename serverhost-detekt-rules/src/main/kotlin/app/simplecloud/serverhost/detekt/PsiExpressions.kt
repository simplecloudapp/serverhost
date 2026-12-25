package app.simplecloud.serverhost.detekt

import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Whether [expression] only reads a value without calling anything: `roots`, `this.roots`, `config.roots`.
 */
internal fun isReferenceChain(expression: KtExpression): Boolean = when (expression) {
    is KtNameReferenceExpression, is KtThisExpression -> true

    is KtDotQualifiedExpression ->
        expression.selectorExpression is KtNameReferenceExpression && isReferenceChain(expression.receiverExpression)

    else -> false
}

/**
 * Whether [expression] is a function value, a lambda or a callable reference, which is stored rather than run when it
 * is assigned: `val delete: (Path) -> Unit = Files::delete`.
 */
internal fun isFunctionValue(expression: KtExpression): Boolean = when (KtPsiUtil.safeDeparenthesize(expression)) {
    is KtLambdaExpression, is KtCallableReferenceExpression -> true
    else -> false
}

/**
 * The name of the call that receives [lambda] as an argument (`lazy` for `lazy { }`, `Thread` for `Thread({ })`),
 * looking through labels, annotations and parentheses; `null` if the lambda is not an argument.
 */
internal fun receivingCallName(lambda: KtLambdaExpression): String? {
    val argument = lambda.parents.firstOrNull {
        it !is KtLabeledExpression && it !is KtAnnotatedExpression && it !is KtParenthesizedExpression
    } as? KtValueArgument ?: return null
    return argument.getStrictParentOfType<KtCallElement>()?.calleeExpression?.text
}

/**
 * The arguments of [call] that pass on the object it runs in: `this`, a reference bound to it (`this::handle`), or an
 * unqualified reference to one of its members (`::handle`).
 */
internal fun thisArguments(call: KtCallExpression): List<KtExpression> {
    val members = call.getStrictParentOfType<KtClassOrObject>()?.declarations.orEmpty().mapNotNull { it.name }
    return call.valueArguments.mapNotNull { it.getArgumentExpression() }.filter { argument ->
        when (argument) {
            is KtThisExpression -> true

            is KtCallableReferenceExpression -> when (val receiver = argument.receiverExpression) {
                null -> argument.callableReference.getReferencedName() in members
                else -> receiver is KtThisExpression
            }

            else -> false
        }
    }
}
