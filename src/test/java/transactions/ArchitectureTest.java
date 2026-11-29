package transactions;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.sql.SQLException;

// A rule may match no classes only while the imported production code gives it nothing to check.
// The exception ends by itself with the first class, method or field the rule applies to, and
// productionClassesResideInKnownLayers fails if a class lands in a package no rule covers.
@AnalyzeClasses(packages = "transactions", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final String DOMAIN = "transactions.domain..";
  private static final String APPLICATION = "transactions.application..";
  private static final String INFRASTRUCTURE = "transactions.infrastructure..";
  private static final String API = "transactions.api..";
  private static final String PERSISTENCE = "transactions.infrastructure.persistence..";
  private static final String MAIN_CLASS = TransactionExecutionApiApplication.class.getName();
  // Package-private in another package, so the class literal is not accessible.
  private static final String EXCEPTION_HANDLER = "transactions.api.ApiExceptionHandler";
  private static final String SPRING_TRANSACTIONAL =
      "org.springframework.transaction.annotation.Transactional";
  private static final String JAKARTA_TRANSACTIONAL = "jakarta.transaction.Transactional";

  @ArchTest
  static void productionClassesResideInKnownLayers(JavaClasses classes) {
    check(
        classes()
            .that()
            .doNotHaveFullyQualifiedName(MAIN_CLASS)
            .should()
            .resideInAnyPackage(DOMAIN, APPLICATION, INFRASTRUCTURE, API),
        classes.stream().allMatch(ArchitectureTest::isMainClass),
        classes);
  }

  @ArchTest
  static void domainDependsOnlyOnJavaAndDomain(JavaClasses classes) {
    check(
        classes()
            .that()
            .resideInAPackage(DOMAIN)
            .should()
            .onlyDependOnClassesThat()
            .resideInAnyPackage("java..", DOMAIN),
        classes.that(resideInAPackage(DOMAIN)).isEmpty(),
        classes);
  }

  @ArchTest
  static void applicationDoesNotDependOnApiOrInfrastructure(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(APPLICATION)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(API, INFRASTRUCTURE),
        classes.that(resideInAPackage(APPLICATION)).isEmpty(),
        classes);
  }

  @ArchTest
  static void applicationClassesAreNotTransactional(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(APPLICATION)
            .should()
            .beAnnotatedWith(SPRING_TRANSACTIONAL)
            .orShould()
            .beAnnotatedWith(JAKARTA_TRANSACTIONAL),
        classes.that(resideInAPackage(APPLICATION)).isEmpty(),
        classes);
  }

  @ArchTest
  static void applicationMethodsAreNotTransactional(JavaClasses classes) {
    check(
        noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage(APPLICATION)
            .should()
            .beAnnotatedWith(SPRING_TRANSACTIONAL)
            .orShould()
            .beAnnotatedWith(JAKARTA_TRANSACTIONAL),
        classes.that(resideInAPackage(APPLICATION)).stream()
            .allMatch(javaClass -> javaClass.getMethods().isEmpty()),
        classes);
  }

  @ArchTest
  static void onlyTheMainClassDependsOnApiOrInfrastructure(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideOutsideOfPackages(API, INFRASTRUCTURE)
            .and()
            .doNotHaveFullyQualifiedName(MAIN_CLASS)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(API, INFRASTRUCTURE),
        classes.that(resideOutsideOfPackages(API, INFRASTRUCTURE)).stream()
            .allMatch(ArchitectureTest::isMainClass),
        classes);
  }

  @ArchTest
  static void apiDoesNotDependOnInfrastructure(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(API)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(INFRASTRUCTURE),
        classes.that(resideInAPackage(API)).isEmpty(),
        classes);
  }

  @ArchTest
  static void infrastructureDoesNotDependOnApi(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(INFRASTRUCTURE)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(API),
        classes.that(resideInAPackage(INFRASTRUCTURE)).isEmpty(),
        classes);
  }

  @ArchTest
  static void onlyPersistenceUsesSqlAndJdbc(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideOutsideOfPackage(PERSISTENCE)
            .and()
            .doNotHaveFullyQualifiedName(EXCEPTION_HANDLER)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("java.sql..", "org.springframework.jdbc.."),
        classes.that(resideOutsideOfPackages(PERSISTENCE)).isEmpty(),
        classes);
  }

  // Spec D18: the handler reads the SQLState for the error log, and nothing else from JDBC.
  @ArchTest
  static void theExceptionHandlerUsesOnlySqlException(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .haveFullyQualifiedName(EXCEPTION_HANDLER)
            .should()
            .dependOnClassesThat(
                resideInAnyPackage("java.sql..", "org.springframework.jdbc..")
                    .and(not(equivalentTo(SQLException.class)))),
        classes.stream().noneMatch(javaClass -> javaClass.getName().equals(EXCEPTION_HANDLER)),
        classes);
  }

  @ArchTest
  static void onlyTheExceptionHandlerDependsOnTheServletContainer(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .doNotHaveFullyQualifiedName(EXCEPTION_HANDLER)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("org.apache.catalina..", "org.apache.tomcat.."),
        classes.stream().allMatch(javaClass -> javaClass.getName().equals(EXCEPTION_HANDLER)),
        classes);
  }

  @ArchTest
  static void noFloatingPointFields(JavaClasses classes) {
    check(
        noFields()
            .should()
            .haveRawType(double.class)
            .orShould()
            .haveRawType(float.class)
            .orShould()
            .haveRawType(Double.class)
            .orShould()
            .haveRawType(Float.class),
        classes.stream().allMatch(javaClass -> javaClass.getFields().isEmpty()),
        classes);
  }

  private static void check(ArchRule rule, boolean nothingToCheckYet, JavaClasses classes) {
    rule.allowEmptyShould(nothingToCheckYet).check(classes);
  }

  private static boolean isMainClass(JavaClass javaClass) {
    return javaClass.getName().equals(MAIN_CLASS);
  }
}
