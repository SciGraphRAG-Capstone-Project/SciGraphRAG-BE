package com.scigraphrag.core.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;

class CoreArchitectureTest {

    private static final JavaClasses CORE_CLASSES =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("com.scigraphrag.core");

    @Test
    void controllersDoNotBypassServiceBoundaries() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAPackage("..controller..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(
                                "..repository..",
                                "..integration..",
                                "..google..",
                                "..refresh..",
                                "..security..",
                                "..messaging.publisher..")
                        .allowEmptyShould(true)
                        .because(
                                "controllers only bind and render HTTP; application services and filters own workflow and security policy");

        rule.check(CORE_CLASSES);
    }

    @Test
    void productionCodeDoesNotUseFieldInjection() {
        ArchRule rule =
                noClasses()
                        .should(haveFieldsAnnotatedForInjection())
                        .because("required dependencies must use constructor injection");

        rule.check(CORE_CLASSES);
    }

    @Test
    void productionCodeDoesNotAnnotateConstructorsForInjection() {
        ArchRule rule =
                noClasses()
                        .should(haveConstructorsAnnotatedForInjection())
                        .because("Spring components use Lombok-generated constructor injection");

        rule.check(CORE_CLASSES);
    }

    @Test
    void repositoryPackagesContainOnlyPersistenceInterfaces() {
        ArchRule rule =
                classes()
                        .that()
                        .resideInAPackage("..repository..")
                        .should()
                        .beInterfaces()
                        .because(
                                "workflow and mapping belong to the owning service implementation");

        rule.check(CORE_CLASSES);
    }

    @Test
    void coreDoesNotDependOnNeo4jOrAiRuntimeSource() {
        ArchRule rule =
                noClasses()
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage("org.neo4j..", "com.scigraphrag.ai..", "scigraphrag..")
                        .because("Core must not import Neo4j or AI runtime source");

        rule.check(CORE_CLASSES);
    }

    @Test
    void jpaEntitiesDoNotUseLombokData() {
        ArchRule rule =
                noClasses()
                        .should(beJpaEntityAnnotatedWithLombokData())
                        .because(
                                "JPA entities require deliberate equality, hash, and mutation behavior");

        rule.check(CORE_CLASSES);
    }

    @Test
    void projectAuthorizationDoesNotDependOnSystemAdministratorRole() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAPackage("..modules.project..")
                        .should()
                        .dependOnClassesThat()
                        .haveFullyQualifiedName(
                                "com.scigraphrag.core.modules.identity.enums.UserSystemRole")
                        .because(
                                "ADMIN is a system-operation role and must never bypass Project membership or effective permission");

        rule.check(CORE_CLASSES);
    }

    private static ArchCondition<JavaClass> haveFieldsAnnotatedForInjection() {
        return new ArchCondition<>("have fields annotated for injection") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaField field : javaClass.getFields()) {
                    if (isInjectionField(field)) {
                        events.add(
                                SimpleConditionEvent.satisfied(
                                        javaClass,
                                        javaClass.getName()
                                                + " uses field injection on "
                                                + field.getName()));
                    }
                }
            }
        };
    }

    private static boolean isInjectionField(JavaField field) {
        return field.isAnnotatedWith("org.springframework.beans.factory.annotation.Autowired")
                || field.isAnnotatedWith("jakarta.inject.Inject")
                || field.isAnnotatedWith("javax.inject.Inject")
                || field.isAnnotatedWith("jakarta.annotation.Resource")
                || field.isAnnotatedWith("javax.annotation.Resource");
    }

    private static ArchCondition<JavaClass> haveConstructorsAnnotatedForInjection() {
        return new ArchCondition<>("have constructors annotated for injection") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                javaClass.getConstructors().stream()
                        .filter(
                                constructor ->
                                        constructor.isAnnotatedWith(
                                                "org.springframework.beans.factory.annotation.Autowired"))
                        .forEach(
                                constructor ->
                                        events.add(
                                                SimpleConditionEvent.satisfied(
                                                        javaClass,
                                                        javaClass.getName()
                                                                + " annotates a constructor with @Autowired")));
            }
        };
    }

    private static ArchCondition<JavaClass> beJpaEntityAnnotatedWithLombokData() {
        return new ArchCondition<>("be a JPA entity annotated with Lombok Data") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                if (javaClass.isAnnotatedWith("jakarta.persistence.Entity")
                        && javaClass.isAnnotatedWith("lombok.Data")) {
                    events.add(
                            SimpleConditionEvent.satisfied(
                                    javaClass,
                                    javaClass.getName()
                                            + " combines jakarta.persistence.Entity and lombok.Data"));
                }
            }
        };
    }
}
