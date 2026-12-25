package app.simplecloud.serverhost.detekt

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

class StyleGuideConfigTest {

    private fun resource(name: String): Map<String, Any?> =
        checkNotNull(javaClass.getResource(name)).openStream().reader().use(StyleGuideConfig::load)

    private fun yaml(text: String): Map<String, Any?> = StyleGuideConfig.load(text.trimIndent().reader())

    // What `detektMain` merges, lowest precedence first: detekt's defaults, this module's config.yml and the shared
    // config/detekt/detekt.yml.
    private val sharedLayers = listOf(
        resource("/default-detekt-config.yml"),
        resource("/config/config.yml"),
        File(System.getProperty("detektConfig")).reader().use(StyleGuideConfig::load),
    )

    @Test
    fun `the shared configuration keeps every style-guide rule active and complete`() {
        assertThat(StyleGuideConfig.problems(sharedLayers)).isEmpty()
    }

    // A boundary's includes/excludes decide which files it checks (`excludes: ['**']` would switch it off), so each
    // change of a boundary's scope, and each new boundary, is a deliberate change here.
    @Test
    fun `each boundary applies to exactly these files`() {
        assertThat(StyleGuideConfig.boundaryScopes(sharedLayers)).isEqualTo(
            mapOf(
                "serverhost>PackageBoundary/processIsGeneric" to mapOf("includes" to listOf("**/runtime/process/**")),
                "serverhost>PackageBoundary/secretsWithoutRest" to mapOf("includes" to listOf("**/runtime/secrets/**")),
                "serverhost>PackageBoundary/deploymentWithoutRest" to
                    mapOf("includes" to listOf("**/runtime/server/deployment/**")),
                "serverhost>PackageBoundary/cliOnlyInLauncher" to mapOf("excludes" to listOf("**/runtime/launcher/**")),
                "style>ForbiddenMethodCall/processBuilderOnlyInProcess" to
                    mapOf("excludes" to listOf("**/runtime/process/**")),
            ),
        )
    }

    @Test
    fun `boundary scopes include every instance with its merged includes and excludes`() {
        val changed = yaml(
            """
            serverhost:
              PackageBoundary/processIsGeneric:
                excludes: ['**']
              PackageBoundary/new:
                active: true
            """,
        )
        val scopes = StyleGuideConfig.boundaryScopes(sharedLayers + changed)
        assertThat(scopes["serverhost>PackageBoundary/processIsGeneric"]).isEqualTo(
            mapOf("includes" to listOf("**/runtime/process/**"), "excludes" to listOf("**")),
        )
        assertThat(scopes["serverhost>PackageBoundary/new"]).isEqualTo(emptyMap<String, Any?>())
    }

    @Test
    fun `reports settings that weaken a style-guide rule`() {
        val weakened = yaml(
            """
            serverhost:
              excludes: ['**/legacy/**']
              NoAnyType:
                active: false
              NoVar:
                ignoreLocalVariables: true
              IfElseShouldBeWhen:
                severity: warning
              OneTopLevelTypePerFile:
                aliases: ['OneClass']
              ForbiddenSafeCallScopeFunction:
                functions: []
              NoSideEffectsInInit:
                ignoreAnnotated: ['Legacy']
              NoMutableStateInObject:
                excludes: ['**/legacy/**']
            style:
              ForbiddenMethodCall:
                includes: ['**/new/**']
            potential-bugs:
              active: false
              MissingPackageDeclaration:
                aliases: ['NoPackage']
                excludes: ['**/legacy/**']
            """,
        )
        assertThat(StyleGuideConfig.problems(sharedLayers + weakened)).containsExactlyInAnyOrder(
            "serverhost: `excludes: [**/legacy/**]`",
            "serverhost>NoAnyType: not active",
            "serverhost>NoVar: `ignoreLocalVariables: true`",
            "serverhost>IfElseShouldBeWhen: `severity: warning`",
            "serverhost>OneTopLevelTypePerFile: `aliases: [OneClass]`",
            "serverhost>ForbiddenSafeCallScopeFunction: `functions: []`",
            "serverhost>NoSideEffectsInInit: `ignoreAnnotated: [Legacy]`",
            "serverhost>NoMutableStateInObject: `excludes: [**/legacy/**]`",
            "style>ForbiddenMethodCall: `includes: [**/new/**]`",
            "potential-bugs: `active: false`",
            "potential-bugs>MissingPackageDeclaration: `aliases: [NoPackage]`",
            "potential-bugs>MissingPackageDeclaration: `excludes: [**/legacy/**]`",
        )
    }

    @Test
    fun `allows boundary instances with includes and excludes, and errors as severity`() {
        val boundaries = yaml(
            """
            serverhost:
              NoVar:
                severity: error
              PackageBoundary/legacy:
                active: true
                excludes: ['**/legacy/**']
                forbidden: ['app.legacy']
            style:
              ForbiddenMethodCall/onlyInProcess:
                active: true
                includes: ['**/process/**']
                methods: ['java.lang.ProcessBuilder.<init>']
            """,
        )
        assertThat(StyleGuideConfig.problems(sharedLayers + boundaries)).isEmpty()
    }

    @Test
    fun `reports a style-guide rule that no layer activates`() {
        val withoutDefaults = listOf(yaml("serverhost:\n  active: true\n"))
        assertThat(StyleGuideConfig.problems(withoutDefaults)).contains("serverhost>NoVar: not active")
    }
}
