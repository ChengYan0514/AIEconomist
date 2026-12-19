package com.paperflow.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

@AnalyzeClasses(packages = "com.paperflow", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
    @ArchTest
    static final ArchRule businessPackagesAreAcyclic = slices().matching("com.paperflow.(*)..")
            .should().beFreeOfCycles();

    @ArchTest
    static final ArchRule modelsAreIndependent = noClasses().that().resideInAPackage("..model..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.servlet..",
                    "org.apache.ibatis..", "com.baomidou..", "java.sql..", "..adapters..");

    @ArchTest
    static final ArchRule paperCoreDoesNotDependOnEnrichment = noClasses().that()
            .resideInAPackage("com.paperflow.paper..")
            .should().dependOnClassesThat().resideInAnyPackage("com.paperflow.library..",
                    "com.paperflow.causal..", "com.paperflow.vector..");

    @ArchTest
    static final ArchRule operationsDoNotImportAdapters = noClasses().that()
            .resideOutsideOfPackages("..adapters..", "com.paperflow.main..")
            .and().doNotHaveFullyQualifiedName("com.paperflow.client.ClientConfiguration")
            .should().dependOnClassesThat().resideInAnyPackage("..adapters..", "com.paperflow.main..",
                    "org.springframework.web..", "jakarta.servlet..", "org.springframework.jdbc..",
                    "org.apache.ibatis..", "java.sql..");

    @ArchTest
    static final ArchRule databaseAccessStaysInPersistenceAndWiring = noClasses().that()
            .resideOutsideOfPackages("..adapters.persistence..", "com.paperflow.main..")
            .and().doNotHaveFullyQualifiedName("com.paperflow.client.ClientConfiguration")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..",
                    "org.apache.ibatis..", "com.baomidou..", "java.sql..");

    @ArchTest
    static final ArchRule webDoesNotAccessDatabases = noClasses().that().resideInAPackage("..adapters.web..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..", "java.sql..",
                    "org.apache.ibatis..", "..adapters.persistence..");
}
