package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry

/**
 * Style guide: no mutable collections. detekt's `ForbiddenMethodCall` doesn't see superclass constructor calls, so
 * `class Names : ArrayList<String>()` or `object : HashMap<String, Int>() {}` would create a mutable collection
 * unreported. This rule reports the superclass constructor call of a class whose constructor
 * `style>ForbiddenMethodCall` forbids: its `methods` entries `<class>.<init>` (without a parameter list) in the same
 * configuration, so the list lives in one place. Needs type resolution (`detektMain`).
 */
class ForbiddenSuperclass(config: Config) :
    Rule(config, "Classes must not extend a class whose constructor ForbiddenMethodCall forbids."),
    RequiresAnalysisApi {

    // The classes whose constructor `style>ForbiddenMethodCall` forbids, with the reason. This rule's configuration
    // is `serverhost>ForbiddenSuperclass`, so its grandparent is the whole configuration.
    private val forbiddenClasses: Map<String, String> by lazy {
        val forbiddenMethodCall = config.parent?.parent?.subConfig("style")?.subConfig("ForbiddenMethodCall")
        val methods: List<*> = forbiddenMethodCall?.valueOrNull<List<*>>("methods").orEmpty()
        val forbiddenMethods = buildList {
            for (entry in methods) {
                val method = when (entry) {
                    is Map<*, *> -> forbiddenMethodOf(entry)
                    else -> ForbiddenMethod(entry.toString(), DEFAULT_REASON)
                }
                add(method)
            }
        }
        val constructors = forbiddenMethods.filter { method -> method.name.endsWith(CONSTRUCTOR_SUFFIX) }
        constructors.associate { constructor ->
            constructor.name.removeSuffix(CONSTRUCTOR_SUFFIX) to constructor.reason
        }
    }

    override fun visitSuperTypeCallEntry(call: KtSuperTypeCallEntry) {
        super.visitSuperTypeCallEntry(call)
        val className = analyze(call) {
            val constructor = call.resolveToCall()?.singleFunctionCallOrNull()?.symbol as? KaConstructorSymbol
            constructor?.containingClassId?.asFqNameString()
        }
        val reason = when (className) {
            null -> null
            else -> forbiddenClasses[className]
        }
        when (reason) {
            null -> Unit
            else -> report(Finding(Entity.from(call), "Don't extend `$className`: $reason"))
        }
    }

    // An entry of `methods` that is a map, with the name as `value` and an optional `reason`; the other entries are
    // only a name.
    private fun forbiddenMethodOf(entry: Map<*, *>): ForbiddenMethod {
        val name = entry["value"].toString()
        val reason = entry["reason"]?.toString() ?: DEFAULT_REASON
        return ForbiddenMethod(name, reason)
    }

    /** A method `style>ForbiddenMethodCall` forbids, with the reason the finding gives. */
    private data class ForbiddenMethod(val name: String, val reason: String)

    private companion object {
        const val CONSTRUCTOR_SUFFIX = ".<init>"
        const val DEFAULT_REASON = "its constructor is forbidden."
    }
}
