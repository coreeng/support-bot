package com.coreeng.supportbot.docanalysis;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.docanalysis.archfixture.contextmode.FixtureMode;
import com.coreeng.supportbot.docanalysis.contextmode.ContextMode;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.EvaluationResult;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Each documentation source is a package directly under {@value #SOURCES_PACKAGE}, such as
 * {@code docanalysis.source.github}, with any subpackages of its own. Nothing outside a source's
 * package may refer to its types, so a source can be replaced without changing the analysis.
 *
 * <p>Each context mode lives in {@value #CONTEXT_MODES_PACKAGE}. A mode refers to no source, and a
 * source refers to modes only through {@link ContextMode}, so a mode can be added without changing
 * a source.
 *
 * <p>ArchUnit reads class files, so it cannot see a use that leaves no trace in them: a compile-time
 * constant is inlined, and a type used only in a catch clause, a cast or a local variable may be
 * missed. Codes and constants that cross the boundary therefore belong in {@code docanalysis}.
 */
class DocumentationSourcePackagesTest {

    static final String SOURCES_PACKAGE = "com.coreeng.supportbot.docanalysis.source";

    static final String CONTEXT_MODES_PACKAGE = "com.coreeng.supportbot.docanalysis.contextmode";

    private static final String FIXTURES_PACKAGE = "com.coreeng.supportbot.docanalysis.archfixture";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.coreeng.supportbot");

    private static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(FIXTURES_PACKAGE);

    @Test
    void nothingOutsideASourcePackageRefersToItsTypes() {
        sourceTypesStayInTheirPackage(SOURCES_PACKAGE).check(PRODUCTION);
    }

    @Test
    void reportsTheAnalysisAndAnotherSourceReferringToASourcesTypes() {
        EvaluationResult result =
                sourceTypesStayInTheirPackage(FIXTURES_PACKAGE + ".source").evaluate(FIXTURES);

        assertThat(result.getFailureReport().getDetails())
                .anySatisfy(detail -> assertThat(detail)
                        .contains("archfixture.FixtureAnalysis")
                        .contains("source.alpha.AlphaSource"))
                .anySatisfy(detail -> assertThat(detail)
                        .contains("source.beta.BetaSource")
                        .contains("source.alpha.internal.AlphaIndex"))
                .allSatisfy(detail -> assertThat(detail).containsAnyOf("FixtureAnalysis", "BetaSource", "GammaMode"));
    }

    @Test
    void noContextModeRefersToASource() {
        contextModesReferToNoSource(SOURCES_PACKAGE, CONTEXT_MODES_PACKAGE).check(PRODUCTION);
    }

    @Test
    void reportsAContextModeReferringToASource() {
        EvaluationResult result = contextModesReferToNoSource(
                        FIXTURES_PACKAGE + ".source", FIXTURES_PACKAGE + ".contextmode")
                .evaluate(FIXTURES);

        assertThat(result.getFailureReport().getDetails()).isNotEmpty().allSatisfy(detail -> assertThat(detail)
                .contains("contextmode.GammaMode")
                .contains("source.alpha.internal.AlphaIndex"));
    }

    @Test
    void sourcesReferToContextModesOnlyThroughTheirSeam() {
        sourcesReferToContextModesOnlyThrough(SOURCES_PACKAGE, CONTEXT_MODES_PACKAGE, ContextMode.class)
                .check(PRODUCTION);
    }

    @Test
    void reportsASourceReferringToAContextModeOtherThanThroughItsInterface() {
        EvaluationResult result = sourcesReferToContextModesOnlyThrough(
                        FIXTURES_PACKAGE + ".source", FIXTURES_PACKAGE + ".contextmode", FixtureMode.class)
                .evaluate(FIXTURES);

        assertThat(result.getFailureReport().getDetails()).isNotEmpty().allSatisfy(detail -> assertThat(detail)
                .contains("source.beta.BetaSource")
                .contains("contextmode.GammaMode"));
    }

    @Test
    void everySourceLivesInASourcePackage() {
        classes()
                .that()
                .implement(DocumentationSource.class)
                .should()
                .resideInAPackage(SOURCES_PACKAGE + ".(*)..")
                .check(PRODUCTION);
    }

    @Test
    void everyContextModeLivesInTheContextModePackage() {
        classes()
                .that()
                .implement(ContextMode.class)
                .should()
                .resideInAPackage(CONTEXT_MODES_PACKAGE)
                .andShould()
                .notBePublic()
                .check(PRODUCTION);
    }

    @Test
    void everySessionLivesInASourcePackageOrTheContextModePackage() {
        classes()
                .that()
                .implement(DocumentationSession.class)
                .should()
                .resideInAnyPackage(SOURCES_PACKAGE + ".(*)..", CONTEXT_MODES_PACKAGE)
                .check(PRODUCTION);
    }

    static ArchRule sourceTypesStayInTheirPackage(String sourcesPackage) {
        return classes()
                .should(
                        new ArchCondition<JavaClass>(
                                "refer to a documentation source's types only from inside that source's package") {
                            @Override
                            public void check(JavaClass origin, ConditionEvents events) {
                                Optional<String> originSource = sourceOf(origin, sourcesPackage);
                                for (Dependency dependency : origin.getDirectDependenciesFromSelf()) {
                                    Optional<String> targetSource =
                                            sourceOf(dependency.getTargetClass(), sourcesPackage);
                                    if (targetSource.isPresent() && !Objects.equals(targetSource, originSource)) {
                                        events.add(
                                                SimpleConditionEvent.violated(dependency, dependency.getDescription()));
                                    }
                                }
                            }
                        });
    }

    static ArchRule contextModesReferToNoSource(String sourcesPackage, String contextModesPackage) {
        return noClasses()
                .that()
                .resideInAPackage(contextModesPackage + "..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(sourcesPackage + "..");
    }

    static ArchRule sourcesReferToContextModesOnlyThrough(
            String sourcesPackage, String contextModesPackage, Class<?> contextModeInterface) {
        return noClasses()
                .that()
                .resideInAPackage(sourcesPackage + "..")
                .should()
                .dependOnClassesThat(
                        resideInAPackage(contextModesPackage + "..").and(not(belongToAnyOf(contextModeInterface))));
    }

    private static Optional<String> sourceOf(JavaClass javaClass, String sourcesPackage) {
        String packageName = javaClass.getBaseComponentType().getPackageName();
        String prefix = sourcesPackage + ".";
        if (!packageName.startsWith(prefix)) {
            return Optional.empty();
        }
        String rest = packageName.substring(prefix.length());
        int dot = rest.indexOf('.');
        return Optional.of(dot < 0 ? rest : rest.substring(0, dot));
    }
}
