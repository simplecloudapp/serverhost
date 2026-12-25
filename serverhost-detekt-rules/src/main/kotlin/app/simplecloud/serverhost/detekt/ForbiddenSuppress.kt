package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtAnnotationEntry

/**
 * Style guide: findings of [StyleGuideRules] are fixed, never suppressed.
 *
 * Reports each argument of `@Suppress`/`@SuppressWarnings` (also `@file:`) that would suppress one of them. The
 * argument is normalised the way detekt does before it compares: every `detekt.`/`detekt:` (in any case, anywhere)
 * is removed, then every quote. detekt then accepts the rule id (with its instance, `PackageBoundary/x`),
 * `ruleSet.id`, `ruleSet:id`, the rule set id and `all`/`ALL`/`All`. detekt also accepts a rule's configured
 * `aliases`; the configuration of style-guide rules may not set any (checked by `StyleGuideConfigTest`), so they are
 * not considered here.
 *
 * The rule is named `ForbiddenSuppress` on purpose: detekt never suppresses findings of a rule with that name, so
 * this rule can't be suppressed itself. It replaces detekt's own `style>ForbiddenSuppress`, which compares exact
 * strings.
 */
class ForbiddenSuppress(config: Config) :
    Rule(config, "Findings of style-guide rules must be fixed, not suppressed.") {

    override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) {
        super.visitAnnotationEntry(annotationEntry)
        when (annotationEntry.shortName?.asString()) {
            in suppressionAnnotations -> reportStyleGuideArguments(annotationEntry)
            else -> Unit
        }
    }

    private fun reportStyleGuideArguments(annotationEntry: KtAnnotationEntry) {
        for (argument in annotationEntry.valueArguments) {
            val argumentText = argument.getArgumentExpression()?.text.orEmpty()
            val suppressedId = normalise(argumentText)
            if (suppressesStyleGuideRule(suppressedId)) {
                val finding = Finding(
                    Entity.from(argument.asElement()),
                    "Don't suppress style-guide rules; fix the finding instead.",
                )
                report(finding)
            }
        }
    }

    private fun normalise(argument: String): String = argument.replace(detektPrefix, "").replace("\"", "")

    private fun suppressesStyleGuideRule(id: String): Boolean {
        val ruleSets = StyleGuideRules.ruleNames.keys
        val ruleSet = ruleSets.firstOrNull { ruleSet -> isQualifiedBy(id, ruleSet) }
        val ruleId = when (ruleSet) {
            null -> id
            else -> id.drop(ruleSet.length + 1)
        }
        return id in everything || id in ruleSets || StyleGuideRules.contains(ruleId)
    }

    // `ruleSet.id` or `ruleSet:id`.
    private fun isQualifiedBy(id: String, ruleSet: String): Boolean =
        id.startsWith("$ruleSet.") || id.startsWith("$ruleSet:")

    private companion object {
        val suppressionAnnotations = setOf("Suppress", "SuppressWarnings")
        val detektPrefix = Regex("detekt[.:]", RegexOption.IGNORE_CASE)
        val everything = setOf("all", "ALL", "All")
    }
}
