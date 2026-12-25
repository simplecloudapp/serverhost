package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtIfExpression

/**
 * Style guide: use `when` instead of `if`-`else`.
 *
 * Guard clauses without an `else` (`if (x) return`) are allowed. An `else if` chain is reported once.
 * Findings point at the condition.
 */
class IfElseShouldBeWhen(config: Config) : Rule(config, "Use `when` instead of `if`-`else`.") {

    override fun visitIfExpression(expression: KtIfExpression) {
        super.visitIfExpression(expression)
        val parentIf = expression.parent?.parent as? KtIfExpression
        when {
            expression.`else` == null -> Unit

            parentIf != null && parentIf.`else` == expression -> Unit

            else -> report(
                Finding(Entity.from(expression.condition ?: expression), "Replace this `if`-`else` with `when`."),
            )
        }
    }
}
