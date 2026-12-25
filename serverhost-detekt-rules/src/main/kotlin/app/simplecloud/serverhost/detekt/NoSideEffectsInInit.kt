package app.simplecloud.serverhost.detekt

import com.intellij.psi.PsiElement
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtAnonymousInitializer
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeList
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Style guide: don't do callbacks in constructors.
 *
 * `init` blocks and secondary constructor bodies may only contain precondition checks (`require`, `check`, ...),
 * also as a loop over a property or parameter (`roots.forEach { require(it.exists()) }`; the loop must check
 * something and its receiver must not call anything). Initialise properties where they are declared.
 *
 * Everything else that runs during construction may compute values but must not have side effects: property
 * initializers and delegates in the class body, interface delegates (`: Runnable by factory.make()`), default values
 * of constructor parameters, arguments of `this(...)`/`super(...)` delegation calls and of the superclass constructor
 * call, and the arguments of the precondition checks themselves (`require(dir.mkdirs())`). Functions are not known
 * to be pure, so a side effect is recognised by two rules:
 * - a call of, or a reference to, a function in [SIDE_EFFECT_CALLS]: functions and constructors that start work,
 *   register callbacks, publish, open sockets, write files or print (`scope.launch {}`, `flow.stateIn(scope)`,
 *   `nats.subscribe(...)`, `Timer()`, `ServerSocket(port)`, `FileWriter(file)`, `dir.mkdirs()`, `Files.write(...)`,
 *   `items.forEach(::println)`, ...). An entry is a simple name, or a fully qualified one
 *   (`java.nio.file.Files.copy`) for a name that pure functions use as well (`copy` of data classes). Every other
 *   function counts as computing a value;
 * - a call of a function (lower-case name, so not a constructor) that receives the object under construction:
 *   `this` (`bus.add(this)`) or a function reference bound to it (`bus.on(this::handle)`, or `bus.on(::handle)` when
 *   `handle` is a member). A bound reference passed to an inline function is not passed on: the function can only
 *   call it right away, so `items.map(::format)` is the same as `items.map { format(it) }`. Unbound references
 *   (`items.map(String::trim)`) are fine. Telling inline functions apart needs type resolution (`detektMain`).
 *
 * Code that only runs later is not checked: lambdas and callable references stored in a property or used as a
 * parameter default (`val delete: (Path) -> Unit = Files::delete`), lambdas passed to a constructor or SAM
 * constructor (upper-case name: `Thread {}`, `Runnable {}`, `CoroutineExceptionHandler {}`) or to a function in
 * [DEFERRED_CALLS] (`lazy`, `flow`, ...), and the functions of object expressions. A lambda that registers a callback
 * through another function (`bus.on { handle(it) }`) is not recognised.
 */
class NoSideEffectsInInit(config: Config) :
    Rule(
        config,
        "Constructors may only validate their arguments. Do not call functions, start work or register callbacks.",
    ),
    RequiresAnalysisApi {

    override fun visitAnonymousInitializer(initializer: KtAnonymousInitializer) {
        super.visitAnonymousInitializer(initializer)
        reportNonPreconditions(initializer.body as? KtBlockExpression)
    }

    override fun visitPrimaryConstructor(constructor: KtPrimaryConstructor) {
        super.visitPrimaryConstructor(constructor)
        for (defaultValue in immediateDefaultValues(constructor.valueParameters)) {
            reportSideEffects(defaultValue)
        }
    }

    override fun visitSecondaryConstructor(constructor: KtSecondaryConstructor) {
        super.visitSecondaryConstructor(constructor)
        for (defaultValue in immediateDefaultValues(constructor.valueParameters)) {
            reportSideEffects(defaultValue)
        }
        val delegationArguments = constructor.getDelegationCallOrNull()?.valueArgumentList
        if (delegationArguments != null) {
            reportSideEffects(delegationArguments)
        }
        reportNonPreconditions(constructor.bodyBlockExpression)
    }

    // The superclass constructor call and interface delegates (`: Runnable by factory.make()`).
    override fun visitSuperTypeList(list: KtSuperTypeList) {
        super.visitSuperTypeList(list)
        for (entry in list.entries) {
            val constructionCode = constructionCode(entry)
            if (constructionCode != null) {
                reportSideEffects(constructionCode)
            }
        }
    }

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        val initializer = property.initializer
        val constructionCode = listOfNotNull(initializer, property.delegateExpression)
        when {
            property.parent !is KtClassBody -> Unit

            initializer != null && isFunctionValue(initializer) -> Unit

            else -> for (expression in constructionCode) {
                reportSideEffects(expression)
            }
        }
    }

    private fun reportNonPreconditions(body: KtBlockExpression?) {
        val statements = body?.statements.orEmpty()
        for (statement in statements) {
            when {
                isPrecondition(statement) -> reportSideEffects(statement)
                else -> report(Finding(Entity.from(statement), "Only precondition checks are allowed in constructors."))
            }
        }
    }

    private fun isPrecondition(statement: KtExpression?): Boolean = when (statement) {
        is KtCallExpression -> statement.calleeExpression?.text in ALLOWED_CALLS

        // `kotlin.require(...)` or a loop of checks
        is KtDotQualifiedExpression ->
            (statement.receiverExpression.text == "kotlin" && isPrecondition(statement.selectorExpression)) ||
                isPreconditionLoop(statement)

        else -> false
    }

    // `roots.forEach { require(...) }`: a non-empty loop of checks over a property or parameter.
    private fun isPreconditionLoop(expression: KtDotQualifiedExpression): Boolean {
        val call = expression.selectorExpression as? KtCallExpression ?: return false
        val lambda = call.lambdaArguments.singleOrNull()?.getLambdaExpression() ?: return false
        val statements = lambda.bodyExpression?.statements.orEmpty()
        return call.calleeExpression?.text == "forEach" &&
            isReferenceChain(expression.receiverExpression) &&
            statements.isNotEmpty() &&
            statements.all(::isPrecondition)
    }

    private fun reportSideEffects(element: PsiElement) {
        val calls = element.collectDescendantsOfType<KtCallExpression>(::runsDuringConstruction, ::isSideEffect)
        val references = element.collectDescendantsOfType<KtCallableReferenceExpression>(::runsDuringConstruction) {
            callsOneOf(it, it.callableReference.getReferencedName(), SIDE_EFFECT_CALLS)
        }
        val sideEffects = calls + references
        for (sideEffect in sideEffects) {
            report(Finding(Entity.from(sideEffect), "Don't start work or register callbacks in constructors."))
        }
    }

    // Constructors and SAM constructors (`Thread {}`, `Runnable {}`) store a lambda instead of running it.
    private fun runsDuringConstruction(element: PsiElement): Boolean = when (element) {
        is KtObjectLiteralExpression, is KtNamedFunction -> false

        is KtLambdaExpression -> {
            val callName = receivingCallName(element).orEmpty()
            callName !in DEFERRED_CALLS && callName.firstOrNull()?.isUpperCase() != true
        }

        else -> true
    }

    private fun isSideEffect(call: KtCallExpression): Boolean {
        val name = call.calleeExpression?.text.orEmpty()
        val passesThis = thisArguments(call).any { it is KtThisExpression || !runsImmediately(call, it) }
        return callsOneOf(call, name, SIDE_EFFECT_CALLS) || (passesThis && name.firstOrNull()?.isLowerCase() == true)
    }

    private companion object {
        val ALLOWED_CALLS = listOf("require", "requireNotNull", "check", "checkNotNull")

        val SIDE_EFFECT_CALLS = listOf(
            "launch",
            "async",
            "runBlocking",
            "launchIn",
            "shareIn",
            "stateIn",
            "start",
            "thread",
            "Timer",
            "schedule",
            "scheduleAtFixedRate",
            "scheduleWithFixedDelay",
            "submit",
            "execute",
            "runAsync",
            "supplyAsync",
            "enqueue",
            "subscribe",
            "register",
            "addListener",
            "addShutdownHook",
            "publish",
            "send",
            "trySend",
            "tryEmit",
            "connect",
            "bind",
            "ServerSocket",
            "Socket",
            "exec",
            "mkdir",
            "mkdirs",
            "createNewFile",
            "createFile",
            "createDirectory",
            "createDirectories",
            "createTempFile",
            "createTempDirectory",
            "delete",
            "deleteIfExists",
            "deleteRecursively",
            "deleteOnExit",
            "createLink",
            "createSymbolicLink",
            "renameTo",
            "move",
            "moveTo",
            "java.nio.file.Files.copy",
            "copyTo",
            "copyRecursively",
            "write",
            "writeString",
            "FileOutputStream",
            "FileWriter",
            "writeText",
            "writeBytes",
            "writeLines",
            "appendText",
            "appendBytes",
            "appendLines",
            "setLastModified",
            "setReadable",
            "setWritable",
            "setExecutable",
            "print",
            "println",
        )

        val DEFERRED_CALLS = listOf("lazy", "flow", "channelFlow", "callbackFlow")
    }
}

// The default values that run when the constructor runs; lambdas and callable references only run later.
private fun immediateDefaultValues(parameters: List<KtParameter>): List<KtExpression> {
    val defaultValues = parameters.mapNotNull { parameter -> parameter.defaultValue }
    return defaultValues.filterNot { defaultValue -> isFunctionValue(defaultValue) }
}

// What a supertype entry runs during construction: the arguments of a superclass constructor call or the
// expression of an interface delegate. Null for an entry without either.
private fun constructionCode(entry: KtSuperTypeListEntry): KtElement? = when (entry) {
    is KtSuperTypeCallEntry -> entry.valueArgumentList
    is KtDelegatedSuperTypeEntry -> entry.delegateExpression
    else -> null
}
