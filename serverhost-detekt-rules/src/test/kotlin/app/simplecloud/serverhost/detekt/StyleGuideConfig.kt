package app.simplecloud.serverhost.detekt

import dev.detekt.core.config.YamlConfig
import java.io.Reader

/**
 * Checks that a detekt configuration doesn't weaken the style-guide rules ([StyleGuideRules]).
 *
 * The configuration is given as the YAML layers detekt merges, lowest precedence first: detekt's defaults, the rules
 * module's config.yml and config/detekt/detekt.yml. Every style-guide rule and its rule set must be active, and may
 * only set the options in [allowedOptions]; the `includes`/`excludes` of instances are pinned by
 * `StyleGuideConfigTest` ([boundaryScopes]). Anything else could switch a rule off for some code: `active: false`, a
 * `severity` below `error` (detekt only fails on errors), `aliases` (further `@Suppress` spellings),
 * `ignoreAnnotated`/`ignoreFunction` or `includes`/`excludes` (only boundary instances use them). Any other key is
 * reported too.
 */
object StyleGuideConfig {

    fun load(reader: Reader): Map<String, Any?> = YamlConfig.load(reader).properties

    /** One line per setting that isn't allowed, e.g. ``serverhost>NoVar: `severity: warning` ``. */
    fun problems(layers: List<Map<String, Any?>>): List<String> =
        StyleGuideRules.ruleNames.flatMap { (ruleSet, rules) ->
            val ruleSetLayers = layers.map { section(it, ruleSet) }
            val ruleSetProblems = merge(ruleSetLayers)
                .filter { (key, value) -> value !is Map<*, *> && !(key == "active" && value == true) }
                .map { (key, value) -> "$ruleSet: `$key: $value`" }
            val ruleIds = (rules + ruleSetLayers.flatMap { it.keys }.filter { it.substringBefore('/') in rules })
                .distinct()
            ruleSetProblems + ruleIds.flatMap { ruleId ->
                ruleProblems(ruleId, merge(ruleSetLayers.map { section(it, ruleId) })).map { "$ruleSet>$ruleId: $it" }
            }
        }

    /**
     * The `includes`/`excludes` of every instance of a style-guide rule (`PackageBoundary/processIsGeneric`), keyed
     * like `serverhost>PackageBoundary/processIsGeneric`. [problems] allows any; `StyleGuideConfigTest` pins them.
     */
    fun boundaryScopes(layers: List<Map<String, Any?>>): Map<String, Map<String, Any?>> =
        StyleGuideRules.ruleNames.flatMap { (ruleSet, rules) ->
            val ruleSetLayers = layers.map { section(it, ruleSet) }
            ruleSetLayers.flatMap { it.keys }
                .filter { '/' in it && it.substringBefore('/') in rules }
                .distinct()
                .map { ruleId ->
                    val settings = merge(ruleSetLayers.map { section(it, ruleId) })
                    "$ruleSet>$ruleId" to settings.filterKeys { it == "includes" || it == "excludes" }
                }
        }.toMap()

    private fun ruleProblems(ruleId: String, settings: Map<String, Any?>): List<String> {
        val allowed = allowedOptions(ruleId)
        val inactive = when (settings["active"]) {
            true -> emptyList()
            else -> listOf("not active")
        }
        return inactive + settings
            .filter { (key, value) -> key != "active" && allowed[key]?.invoke(value) != true }
            .map { (key, value) -> "`$key: $value`" }
    }

    // The options a style-guide rule may set besides `active: true`, with the values they may have.
    private fun allowedOptions(ruleId: String): Map<String, (Any?) -> Boolean> {
        val any: (Any?) -> Boolean = { true }
        val common = mapOf<String, (Any?) -> Boolean>(
            "severity" to { it.toString().lowercase() == "error" },
            "aliases" to { it == emptyList<String>() },
        )
        // An instance (`PackageBoundary/processIsGeneric`) is a boundary: its includes/excludes say where it applies.
        val instance = when {
            '/' in ruleId -> mapOf("includes" to any, "excludes" to any)
            else -> emptyMap()
        }
        val own = when (ruleId.substringBefore('/')) {
            "ForbiddenMethodCall" -> mapOf("methods" to any)

            "PackageBoundary" -> mapOf("forbidden" to any)

            // detekt's default
            "MissingPackageDeclaration" -> mapOf<String, (Any?) -> Boolean>("excludes" to { it == listOf("**/*.kts") })

            else -> emptyMap()
        }
        return common + instance + own
    }

    @Suppress("UNCHECKED_CAST")
    private fun section(yaml: Map<String, Any?>, key: String): Map<String, Any?> =
        yaml[key] as? Map<String, Any?> ?: emptyMap()

    private fun merge(layers: List<Map<String, Any?>>): Map<String, Any?> =
        layers.fold(emptyMap()) { merged, layer -> merged + layer }
}
