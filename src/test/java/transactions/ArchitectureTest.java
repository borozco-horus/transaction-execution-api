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

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import java.sql.SQLException;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Repository;
import org.springframework.web.bind.annotation.RestController;
import transactions.api.error.ApiExceptionHandler;
import transactions.api.error.ErrorLogDescription;
import transactions.application.command.TransactionProvider;

// A rule may match no classes only while the imported production code gives it nothing to check.
// The exception ends by itself with the first class, method or field the rule applies to, and
// productionClassesResideInKnownLayers fails if a class lands in a package no rule covers.
@AnalyzeClasses(packages = "transactions", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final String DOMAIN = "transactions.domain..";
  private static final String APPLICATION = "transactions.application..";
  private static final String COMMAND = "transactions.application.command..";
  private static final String QUERY = "transactions.application.query..";
  private static final String INFRASTRUCTURE = "transactions.infrastructure..";
  private static final String API = "transactions.api..";
  private static final String PERSISTENCE = "transactions.infrastructure.persistence..";
  private static final String PROVIDER = "transactions.infrastructure.provider..";
  private static final String MAIN_CLASS = TransactionExecutionApiApplication.class.getName();
  private static final String EXCEPTION_HANDLER = ApiExceptionHandler.class.getName();
  private static final String ERROR_LOG_DESCRIPTION = ErrorLogDescription.class.getName();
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
            .doNotHaveFullyQualifiedName(ERROR_LOG_DESCRIPTION)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("java.sql..", "org.springframework.jdbc.."),
        classes.that(resideOutsideOfPackages(PERSISTENCE)).isEmpty(),
        classes);
  }

  // Spec D18: the error log description reads the SQLState, and nothing else from JDBC.
  @ArchTest
  static void theErrorLogDescriptionUsesOnlySqlException(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .haveFullyQualifiedName(ERROR_LOG_DESCRIPTION)
            .should()
            .dependOnClassesThat(
                resideInAnyPackage("java.sql..", "org.springframework.jdbc..")
                    .and(not(equivalentTo(SQLException.class)))),
        classes.stream().noneMatch(javaClass -> javaClass.getName().equals(ERROR_LOG_DESCRIPTION)),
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

  @ArchTest
  static void commandSideDoesNotDependOnQuerySide(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(COMMAND)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(QUERY),
        classes.that(resideInAPackage(COMMAND)).isEmpty(),
        classes);
  }

  @ArchTest
  static void querySideDoesNotDependOnCommandSide(JavaClasses classes) {
    check(
        noClasses()
            .that()
            .resideInAPackage(QUERY)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(COMMAND),
        classes.that(resideInAPackage(QUERY)).isEmpty(),
        classes);
  }

  @ArchTest
  static void handlersLiveOnOneSideAndExposeOnlyHandle(JavaClasses classes) {
    check(
        classes()
            .that()
            .resideInAPackage(APPLICATION)
            .and()
            .haveSimpleNameEndingWith("Handler")
            .should()
            .resideInAnyPackage(COMMAND, QUERY)
            .andShould(haveOnePublicMethodNamedHandle()),
        noneNamed(classes, APPLICATION, "Handler"),
        classes);
  }

  @ArchTest
  static void commandsAreRecordsOnTheCommandSide(JavaClasses classes) {
    check(
        classes()
            .that()
            .resideInAPackage(APPLICATION)
            .and()
            .haveSimpleNameEndingWith("Command")
            .should()
            .resideInAPackage(COMMAND)
            .andShould()
            .beRecords(),
        noneNamed(classes, APPLICATION, "Command"),
        classes);
  }

  @ArchTest
  static void queriesAreRecordsOnTheQuerySide(JavaClasses classes) {
    check(
        classes()
            .that()
            .resideInAPackage(APPLICATION)
            .and()
            .haveSimpleNameEndingWith("Query")
            .should()
            .resideInAPackage(QUERY)
            .andShould()
            .beRecords(),
        noneNamed(classes, APPLICATION, "Query"),
        classes);
  }

  @ArchTest
  static void controllersAreNamedAndLiveInTheApiPackage(JavaClasses classes) {
    check(
        classes()
            .that()
            .areAnnotatedWith(RestController.class)
            .should()
            .resideInAPackage("transactions.api")
            .andShould()
            .haveSimpleNameEndingWith("Controller"),
        classes.stream().noneMatch(javaClass -> javaClass.isAnnotatedWith(RestController.class)),
        classes);
  }

  @ArchTest
  static void persistenceAdaptersAreNamedAfterJdbc(JavaClasses classes) {
    check(
        classes()
            .that()
            .areAnnotatedWith(Repository.class)
            .should()
            .resideInAPackage(PERSISTENCE)
            .andShould()
            .haveSimpleNameStartingWith("Jdbc"),
        classes.stream().noneMatch(javaClass -> javaClass.isAnnotatedWith(Repository.class)),
        classes);
  }

  @ArchTest
  static void providerAdaptersAreNamedAfterHttp(JavaClasses classes) {
    check(
        classes()
            .that()
            .implement(TransactionProvider.class)
            .should()
            .resideInAPackage(PROVIDER)
            .andShould()
            .haveSimpleNameStartingWith("Http"),
        classes.stream()
            .noneMatch(javaClass ->
                javaClass.isAssignableTo(TransactionProvider.class) && !javaClass.isInterface()),
        classes);
  }

  @ArchTest
  static void configurationClassesAreNamedConfiguration(JavaClasses classes) {
    check(
        classes()
            .that()
            .areAnnotatedWith(Configuration.class)
            .should()
            .haveSimpleNameEndingWith("Configuration"),
        classes.stream().noneMatch(javaClass -> javaClass.isAnnotatedWith(Configuration.class)),
        classes);
  }

  private static ArchCondition<JavaClass> haveOnePublicMethodNamedHandle() {
    return ArchCondition.from(
        DescribedPredicate.describe(
            "have exactly one public method, named handle",
            javaClass -> {
              var publicMethods =
                  javaClass.getMethods().stream()
                      .filter(method -> method.getModifiers().contains(JavaModifier.PUBLIC))
                      .toList();
              return publicMethods.size() == 1
                  && publicMethods.getFirst().getName().equals("handle");
            }));
  }

  private static boolean noneNamed(JavaClasses classes, String layer, String suffix) {
    return classes.that(resideInAPackage(layer)).stream()
        .noneMatch(javaClass -> javaClass.getSimpleName().endsWith(suffix));
  }

  private static void check(ArchRule rule, boolean nothingToCheckYet, JavaClasses classes) {
    rule.allowEmptyShould(nothingToCheckYet).check(classes);
  }

  private static boolean isMainClass(JavaClass javaClass) {
    return javaClass.getName().equals(MAIN_CLASS);
  }
}
