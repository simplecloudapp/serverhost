package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Style guide: no mutable global or singleton state. An `object`, a companion object, an enum class or a file holds
 * only constants and pure functions; state lives in a class instance that is passed explicitly.
 *
 * Reports such properties (also in the body of an enum entry and the `val`/`var` parameters of an enum class) that
 * are a `var`, or whose type (declared, inferred, of the initializer or of the delegate, also as a type argument:
 * `Map<String, Job>`) is mutable state: `Any` (a lock object), a class in one of [STATE_PACKAGES] (atomics) or a
 * subtype of one of [STATE_TYPES]: lazy values (`by lazy`, `Lazy<T>`), mutable and concurrent collections, locks,
 * threads and thread locals, executors, futures, coroutine scopes and jobs, mutable flows, channels, HTTP clients,
 * string builders and random number generators. Also reports such an object or enum class that is mutable state
 * itself, through a supertype (`object Cache : ConcurrentHashMap<String, Int>()`) or an interface delegate
 * (`object Names : List<String> by CopyOnWriteArrayList()`). Constants, `Regex`, loggers, immutable collections and
 * plain data are fine. Needs type resolution (`detektMain`).
 *
 * Not recognised: state hidden inside another type (`val settings = Settings(executor = ...)`) and arrays.
 */
class NoMutableStateInObject(config: Config) :
    Rule(config, "Objects, companion objects and files may hold only constants and pure functions, no mutable state."),
    RequiresAnalysisApi {

    override fun visitObjectDeclaration(declaration: KtObjectDeclaration) {
        super.visitObjectDeclaration(declaration)
        when {
            declaration.isObjectLiteral() -> Unit
            else -> report(declaration, supertypeState(declaration))
        }
    }

    override fun visitClass(klass: KtClass) {
        super.visitClass(klass)
        when {
            !klass.isEnum() -> Unit

            else -> {
                report(klass, supertypeState(klass))
                reportParameterState(klass)
            }
        }
    }

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        val reason = when {
            !isGlobal(property) || property.hasModifier(KtTokens.CONST_KEYWORD) -> null
            property.isVar -> "is a `var`"
            property.initializer == null && property.delegateExpression == null -> null
            else -> typeState(property)
        }
        report(property, reason)
    }

    // The `val`/`var` parameters of an enum class are its properties.
    private fun reportParameterState(enumClass: KtClass) {
        for (parameter in enumClass.primaryConstructorParameters) {
            if (parameter.hasValOrVar()) {
                report(parameter, parameterState(parameter))
            }
        }
    }

    // Why the type of [property], of its initializer or of its delegate is mutable state, or null.
    private fun typeState(property: KtProperty): String? = analyze(property) {
        val types = listOfNotNull(
            property.returnType,
            property.initializer?.expressionType,
            property.delegateExpression?.expressionType,
        )
        types.firstNotNullOfOrNull { type -> mutableState(type) }
    }

    private fun report(declaration: KtNamedDeclaration, reason: String?) {
        when (reason) {
            null -> Unit

            else -> report(
                Finding(
                    Entity.atName(declaration),
                    "`${declaration.name}` $reason: objects and files hold no mutable state. Pass state explicitly.",
                ),
            )
        }
    }

    // Why an object or enum class is mutable state through a supertype or an interface delegate, or null.
    private fun supertypeState(declaration: KtClassOrObject): String? = analyze(declaration) {
        val stateName = when (val classType = declaration.classSymbol?.defaultType) {
            is KaClassType -> stateType(classType)
            else -> null
        }
        val delegateEntries = declaration.superTypeListEntries.filterIsInstance<KtDelegatedSuperTypeEntry>()
        val delegateExpressions = delegateEntries.mapNotNull { entry -> entry.delegateExpression }
        val delegateTypes = delegateExpressions.mapNotNull { expression -> expression.expressionType }
        val delegateState = delegateTypes.firstNotNullOfOrNull { type -> mutableState(type) }
        when {
            stateName != null -> "is mutable state (`$stateName`)"
            delegateState != null -> "delegates to a value that $delegateState"
            else -> null
        }
    }

    // Why a `val`/`var` parameter of an enum class is mutable state, or null.
    private fun parameterState(parameter: KtParameter): String? = when {
        parameter.isMutable -> "is a `var`"
        else -> analyze(parameter) { mutableState(parameter.returnType) }
    }

    // Top-level properties and properties of objects, companion objects, enum classes and enum entries (also
    // singletons).
    private fun isGlobal(property: KtProperty): Boolean = when (val owner = property.containingClassOrObject) {
        null -> property.isTopLevel
        is KtObjectDeclaration -> !owner.isObjectLiteral()
        is KtEnumEntry -> true
        is KtClass -> owner.isEnum()
        else -> false
    }

    // Why [type] is mutable state, or null.
    private fun KaSession.mutableState(type: KaType): String? {
        val classType = upperBound(type) as? KaClassType ?: return null
        val stateName = stateType(classType)
        return when {
            classType.classId.asFqNameString() == "kotlin.Any" -> "is an `Any` (a lock object)"
            stateName == "kotlin.Lazy" -> "is created lazily"
            stateName != null -> "holds mutable state (`$stateName`)"
            else -> typeArgumentState(classType)
        }
    }

    // Why a type argument of [classType] is mutable state (`Map<String, Job>`), or null.
    private fun KaSession.typeArgumentState(classType: KaClassType): String? {
        val typeArguments = classType.typeArguments.mapNotNull { argument -> argument.type }
        return typeArguments.firstNotNullOfOrNull { type -> mutableState(type) }
    }
}

// The state type that [classType] is or extends, or null.
private fun KaSession.stateType(classType: KaClassType): String? {
    val types = listOf(classType) + classType.allSupertypes
    val names = types.filterIsInstance<KaClassType>().map { type -> type.classId.asFqNameString() }
    return names.firstOrNull { name -> isStateClass(name) }
}

private fun isStateClass(name: String): Boolean =
    name in STATE_TYPES || STATE_PACKAGES.any { statePackage -> name.startsWith("$statePackage.") }

// A Java `List<T>` is seen as `(Mutable)List<T>!`; only the read-only upper bound says what the type promises.
private fun upperBound(type: KaType): KaType = when (type) {
    is KaFlexibleType -> type.upperBound
    else -> type
}

private val STATE_TYPES = setOf(
    "kotlin.Lazy",
    "kotlin.collections.MutableCollection",
    "kotlin.collections.MutableMap",
    "java.util.concurrent.locks.Lock",
    "java.util.concurrent.locks.ReadWriteLock",
    "java.util.concurrent.Semaphore",
    "java.util.concurrent.CountDownLatch",
    "kotlinx.coroutines.sync.Mutex",
    "kotlinx.coroutines.sync.Semaphore",
    "java.lang.Thread",
    "java.lang.ThreadLocal",
    "java.util.Timer",
    "java.util.concurrent.Executor",
    "java.util.concurrent.Future",
    "java.util.concurrent.CompletionStage",
    "kotlinx.coroutines.ExecutorCoroutineDispatcher",
    "kotlinx.coroutines.CoroutineScope",
    "kotlinx.coroutines.Job",
    "kotlinx.coroutines.flow.MutableSharedFlow",
    "kotlinx.coroutines.channels.SendChannel",
    "okhttp3.OkHttpClient",
    "java.net.http.HttpClient",
    "java.lang.StringBuilder",
    "java.lang.StringBuffer",
    // Also SecureRandom: thread-safe, but still a shared generator; create or pass one explicitly.
    "java.util.Random",
    "kotlin.random.Random",
)

private val STATE_PACKAGES = setOf("java.util.concurrent.atomic", "kotlinx.atomicfu", "kotlin.concurrent.atomics")
