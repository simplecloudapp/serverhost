package app.simplecloud.serverhost.detekt

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

/**
 * The `serverhost` rule set: the style-guide rules of [StyleGuideRules].
 */
class ServerHostRuleSetProvider : RuleSetProvider {

    override val ruleSetId: RuleSetId = RuleSetId(StyleGuideRules.RULE_SET_ID)

    override fun instance(): RuleSet = RuleSet(ruleSetId, StyleGuideRules.serverhostRules)
}
