package com.openride.common.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.openride")
class ModuleBoundariesArchTest {

  @ArchTest
  static final ArchRule tripDoesNotReachIntoOtherModuleInternals =
      noClasses()
          .that()
          .resideInAPackage("com.openride.trip..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.openride.user.domain..", "com.openride.user.infra..",
              "com.openride.driver.domain..", "com.openride.driver.infra..");

  @ArchTest
  static final ArchRule driverDoesNotReachIntoOtherModuleInternals =
      noClasses()
          .that()
          .resideInAPackage("com.openride.driver..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.openride.user.domain..", "com.openride.user.infra..",
              "com.openride.trip.domain..", "com.openride.trip.infra..");

  @ArchTest
  static final ArchRule userDoesNotReachIntoOtherModuleInternals =
      noClasses()
          .that()
          .resideInAPackage("com.openride.user..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.openride.driver..",
              "com.openride.trip..");

  @ArchTest
  static final ArchRule commonStaysIndependent =
      noClasses()
          .that()
          .resideInAPackage("com.openride.common..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.openride.user..", "com.openride.driver..", "com.openride.trip..");
}
