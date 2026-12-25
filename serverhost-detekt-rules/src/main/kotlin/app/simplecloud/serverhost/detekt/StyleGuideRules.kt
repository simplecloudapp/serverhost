package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Rule

/**
 * The rules that enforce the style guide; each rule's KDoc says which part of the guide it enforces. This is the one
 * list the rule set provider, the suppression check ([ForbiddenSuppress]) and the baseline check (`BaselineCheck.kt`)
 * read: findings of these rules are never suppressed or baselined.
 */
object StyleGuideRules {

    const val RULE_SET_ID = "serverhost"

    /** The rules of the `serverhost` rule set. */
    val serverhostRules: List<(Config) -> Rule> = listOf(
        ::ForbiddenSafeCallScopeFunction,
        ::ForbiddenSuperclass,
        ::ForbiddenSuppress,
        ::IfElseShouldBeWhen,
        ::NoAnyType,
        ::NoInferredAnyType,
        ::NoMutableStateInObject,
        ::NoSideEffectsInInit,
        ::NoVar,
        ::OneTopLevelTypePerFile,
        ::PackageBoundary,
        ::PackageMatchesDirectory,
    )

    /**
     * detekt's own rules that config/detekt/detekt.yml configures for the style guide, by rule set: mutable
     * collections, and a package declaration in every file, which the path patterns of the package boundaries rely on
     * (with [PackageMatchesDirectory]). Every instance counts, e.g. `ForbiddenMethodCall/processBuilderOnlyInProcess`.
     */
    private val detektRules: Map<String, List<String>> = mapOf(
        "style" to listOf("ForbiddenMethodCall"),
        "potential-bugs" to listOf("MissingPackageDeclaration"),
    )

    /** The rule names by rule set id. */
    val ruleNames: Map<String, List<String>> =
        detektRules + (RULE_SET_ID to serverhostRules.map { rule -> rule(Config.empty).ruleName.value })

    /** Whether [ruleId], a rule name with an optional instance (`PackageBoundary/processIsGeneric`), is one of them. */
    fun contains(ruleId: String): Boolean = ruleId.substringBefore('/') in ruleNames.values.flatten()
}
