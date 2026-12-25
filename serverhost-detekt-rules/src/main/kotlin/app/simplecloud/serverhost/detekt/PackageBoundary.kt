package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import dev.detekt.api.ValueWithReason
import dev.detekt.api.config
import dev.detekt.api.valuesWithReason
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression

/**
 * Package boundaries: the files an instance of this rule runs on (its `includes`/`excludes` in
 * config/detekt/detekt.yml, e.g. `PackageBoundary/processIsGeneric`) must not use anything listed in its `forbidden`
 * entries. An entry is a package, which covers its declarations and sub-packages, or a class, which covers the class
 * and its members.
 *
 * The check works on resolved declarations and types, not on text, so it sees through imports, `*` imports, fully
 * qualified names and typealiases declared elsewhere. It reports
 * - names that resolve to a forbidden declaration or to a typealias of a forbidden type (types, type arguments,
 *   calls, constructors, properties, annotations, callable references, imports), or whose value has a forbidden type
 *   (`server.name` where `server` came from elsewhere);
 * - calls of allowed functions, operators (`holder[0]`, `holder + other`, `-holder`) and callable references
 *   (`holder::get`, `::consume`) whose result has a forbidden type (`register(find())`; the type of a reference
 *   includes its parameters), and destructured values of a forbidden type (`val (server) = holder`);
 * - `*` imports of a forbidden package.
 * A type contains a forbidden type if it is one, aliases one or has one as type argument (`List<Server>`).
 *
 * Not covered: reflection (`Class.forName("...")`) and names in KDoc. Needs type resolution (`detektMain`).
 */
class PackageBoundary(config: Config) :
    Rule(config, "Code inside a package boundary must not use the packages the boundary forbids."),
    RequiresAnalysisApi {

    private val forbidden: List<ValueWithReason> by config(valuesWithReason()) { it.toList() }

    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        when {
            importDirective.isAllUnder -> reportForbidden(importDirective) {
                listOfNotNull(importDirective.importedFqName?.asString())
            }

            else -> Unit
        }
    }

    override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
        super.visitSimpleNameExpression(expression)
        reportForbidden(expression) { names(expression) }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.calleeExpression as? KtSimpleNameExpression
        reportForbidden(expression) {
            when {
                // Already reported as a name.
                callee != null && names(callee).any { forbiddenEntry(it) != null } -> emptyList()

                else -> names(expression.expressionType)
            }
        }
    }

    // Operators and callable references whose result has a forbidden type.
    override fun visitExpression(expression: KtExpression) {
        super.visitExpression(expression)
        when (expression) {
            is KtArrayAccessExpression, is KtBinaryExpression, is KtUnaryExpression ->
                reportForbidden(expression) { names(expression.expressionType) }

            is KtCallableReferenceExpression -> reportForbidden(expression) {
                when {
                    // Already reported as a name.
                    names(expression.callableReference).any { forbiddenEntry(it) != null } -> emptyList()

                    else -> names(expression.expressionType)
                }
            }

            else -> Unit
        }
    }

    override fun visitDestructuringDeclarationEntry(multiDeclarationEntry: KtDestructuringDeclarationEntry) {
        super.visitDestructuringDeclarationEntry(multiDeclarationEntry)
        reportForbidden(multiDeclarationEntry) { names(multiDeclarationEntry.returnType) }
    }

    private fun reportForbidden(element: KtElement, names: KaSession.() -> List<String>) {
        val entry = when {
            forbidden.isEmpty() -> null
            else -> analyze(element) { names() }.firstNotNullOfOrNull(::forbiddenEntry)
        }
        when (entry) {
            null -> Unit

            else -> report(
                Finding(
                    Entity.from(element),
                    "`${entry.value}` is outside this package boundary: ${entry.reason ?: "don't use it here."}",
                ),
            )
        }
    }

    private fun forbiddenEntry(name: String): ValueWithReason? =
        forbidden.firstOrNull { name == it.value || name.startsWith(it.value + ".") }

    // The declarations a name resolves to and, for a variable, property or parameter, the type of its value. Package
    // names (`app` in `app.server.Server`) don't count; what they qualify is checked.
    private fun KaSession.names(expression: KtSimpleNameExpression): List<String> {
        val symbols = expression.mainReference.resolveToSymbols()
        val valueType = when {
            symbols.any { it is KaVariableSymbol } -> expression.expressionType
            else -> null
        }
        return symbols.flatMap { names(it) } + names(valueType)
    }

    private fun KaSession.names(symbol: KaSymbol): List<String> = when (symbol) {
        is KaTypeAliasSymbol -> listOfNotNull(symbol.classId?.asFqNameString()) + names(symbol.expandedType)
        is KaClassLikeSymbol -> listOfNotNull(symbol.classId?.asFqNameString())
        is KaConstructorSymbol -> listOfNotNull(symbol.containingClassId?.asFqNameString())
        is KaCallableSymbol -> listOfNotNull(symbol.callableId?.asSingleFqName()?.asString())
        else -> emptyList()
    }

    // The classes a type consists of: itself, the typealias it was written as and its type arguments.
    private fun KaSession.names(type: KaType?): List<String> = when (type) {
        null -> emptyList()

        is KaFlexibleType -> names(type.lowerBound) + names(type.upperBound)

        is KaClassType ->
            listOf(type.classId.asFqNameString()) +
                names(type.abbreviation) +
                type.typeArguments.flatMap { names(it.type) }

        else -> names(type.abbreviation)
    }
}
