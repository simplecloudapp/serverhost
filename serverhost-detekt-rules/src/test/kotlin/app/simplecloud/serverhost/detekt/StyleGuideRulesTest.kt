package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class StyleGuideRulesTest {

    @Test
    fun `the provider registers exactly the serverhost rules`() {
        val names = ServerHostRuleSetProvider().instance().rules.keys.map { it.value }
        assertThat(names).containsExactlyInAnyOrderElementsOf(StyleGuideRules.ruleNames.getValue("serverhost"))
    }

    // detekt only runs rules its config lists, so every rule needs an entry in the plugin's default config.
    @Test
    fun `every serverhost rule is active in the default config`() {
        val config = checkNotNull(javaClass.getResource("/config/config.yml")).readText()
        StyleGuideRules.serverhostRules.map { it(Config.empty).ruleName.value }.forEach {
            assertThat(config).contains("  $it:\n    active: true\n")
        }
    }

    @Test
    fun `contains every instance of the configured detekt rules and nothing else`() {
        assertThat(StyleGuideRules.contains("NoVar")).isTrue()
        assertThat(StyleGuideRules.contains("ForbiddenMethodCall")).isTrue()
        assertThat(StyleGuideRules.contains("PackageBoundary/aBoundaryAddedLater")).isTrue()
        assertThat(StyleGuideRules.contains("LongMethod")).isFalse()
        assertThat(StyleGuideRules.contains("NoVarX")).isFalse()
    }
}
