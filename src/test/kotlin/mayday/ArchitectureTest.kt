package mayday

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.library.freeze.FreezingArchRule
import com.tngtech.archunit.library.freeze.TextFileBasedViolationStore
import kotlin.test.Test

/** Not contexts: the adapters that contexts share, and the classes that the build generates from proto/. */
private val NO_CONTEXT = setOf("shared", "api")
private val ADAPTERS = Regex("""mayday\.(api|\w+\.(application|infrastructure|domain\.secondary\.\w+))(\..*)?""")
private val OPEN_TO_OTHERS = Regex("""mayday\.\w+\.domain\.(model|primary)(\..*)?""")
private val MODEL = Regex("""mayday\.\w+\.domain\.model(\..*)?""")
private val MODEL_LIBRARIES = Regex("""(java|kotlin|org\.jetbrains\.annotations|org\.springframework\.security)(\..*)?""")

/**
 * The rules of docs/architecture.md. For a frozen rule, a file in src/test/resources/architecture holds the violations from before
 * the rule. A violation that is not in the file fails. The files only get shorter.
 */
class ArchitectureTest {
    @Test
    fun `a developer calls an adapter from the domain and the build fails`() =
        rule("the domain uses no adapter") { c ->
            c.uses { c.inDomain() && it.packageName.matches(ADAPTERS) }.map { "${c.file()} uses ${it.file()}" }
        }.check(mayday)

    @Test
    fun `a developer uses a library or a service in the domain model and the build fails`() =
        frozen("libraries-in-the-domain-model", "the domain model uses only the standard library and Spring Security") { c ->
            c
                .uses { c.packageName.matches(MODEL) && !it.packageName.matches(MODEL) && !it.packageName.matches(MODEL_LIBRARIES) }
                .map { "${c.file()} uses ${it.file()}" }
        }.check(mayday)

    @Test
    fun `a developer calls the internals of another context and the build fails`() =
        rule("a context uses only the model and the primary ports of another context") { c ->
            c
                .uses { it.isInOtherContextThan(c) && c.context() != null && !it.packageName.matches(OPEN_TO_OTHERS) }
                .filterNot { it.packageName.endsWith(".domain.secondary") && c.implements(it) }
                .map { "${c.file()} uses ${it.file()}" }
        }.check(mayday)

    @Test
    fun `a developer adds the code of one context to the shared package and the build fails`() =
        frozen("contexts-in-shared", "the shared package knows no context") { c ->
            c
                .uses { c.packageName.startsWith("mayday.shared") && it.context() != null }
                .map { "${c.file()} knows ${it.contextOrInternals()}" }
        }.check(mayday)

    private fun frozen(
        file: String,
        description: String,
        violations: (JavaClass) -> List<String>,
    ): ArchRule = FreezingArchRule.freeze(rule(description, violations)).persistIn(TextFileBasedViolationStore { "$file.txt" })

    /** Reports each violation once, so the number of calls in a class does not change the baseline. */
    private fun rule(
        description: String,
        violations: (JavaClass) -> List<String>,
    ): ArchRule =
        classes()
            .should(
                object : ArchCondition<JavaClass>("follow the rule") {
                    private val found = sortedMapOf<String, JavaClass>()

                    override fun check(
                        item: JavaClass,
                        events: ConditionEvents,
                    ) = violations(item).forEach { found.putIfAbsent(it, item) }

                    override fun finish(events: ConditionEvents) =
                        found.forEach { (message, item) -> events.add(SimpleConditionEvent.violated(item, message)) }
                },
            ).`as`(description)

    private fun JavaClass.uses(matching: (JavaClass) -> Boolean): List<JavaClass> =
        directDependenciesFromSelf.map { it.targetClass.baseComponentType }.distinct().filter(matching)

    private fun JavaClass.context(): String? =
        packageName.split('.').let { p -> p.getOrNull(1)?.takeIf { p[0] == "mayday" && it !in NO_CONTEXT } }

    /** The context, or the exact package when it is internal: a file that knows a context must not start to use its repositories. */
    private fun JavaClass.contextOrInternals() = if (packageName.matches(OPEN_TO_OTHERS)) context() else packageName.removePrefix("mayday.")

    private fun JavaClass.isInOtherContextThan(c: JavaClass) = context() != null && context() != c.context()

    private fun JavaClass.inDomain() = packageName.matches(Regex("""mayday\.\w+\.domain\..*""")) && !packageName.matches(ADAPTERS)

    /** The class or a class around it implements [port] or the port around it. */
    private fun JavaClass.implements(port: JavaClass) =
        port.withEnclosing().any { p -> p.isInterface && withEnclosing().any { it.isAssignableTo(p.name) } }

    private fun JavaClass.withEnclosing() = generateSequence(this) { it.enclosingClass.orElse(null) }

    private fun JavaClass.file() = name.substringBefore('$').removePrefix("mayday.")

    private companion object {
        val mayday = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("mayday")
    }
}
