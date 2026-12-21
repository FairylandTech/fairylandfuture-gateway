package com.fairylandfuture.gateway;

import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * 检查分层依赖和编码约定。
 */
class ArchitectureTest {

    private static final String ROOT = "com.fairylandfuture.gateway";
    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages(ROOT);
    private static final JavaClasses ALL = new ClassFileImporter().importPackages(ROOT);

    @Test
    void domainDependsOnlyOnTheJdkAndCommon() {
        classes().that().resideInAPackage(ROOT + ".domain..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(ROOT + ".domain..", ROOT + ".common.exception..", ROOT + ".common.enums..",
                        ROOT + ".common.support..", "java..", "lombok..")
                .check(MAIN);
    }

    @Test
    void applicationDoesNotDependOnOuterLayers() {
        noClasses().that().resideInAPackage(ROOT + ".application..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(ROOT + ".infrastructure..", ROOT + ".interfaces..", "com.baomidou..",
                        "org.apache.ibatis..", "jakarta.servlet..", "org.springframework.web..")
                .check(MAIN);
    }

    @Test
    void infrastructureDoesNotDependOnOuterLayers() {
        noClasses().that().resideInAPackage(ROOT + ".infrastructure..")
                .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".interfaces..", ROOT + ".application..")
                .check(MAIN);
    }

    /**
     * 领域对象只在应用层和基础设施层使用,接口层通过 application.contract 传递数据。
     */
    @Test
    void interfacesDependOnlyOnApplication() {
        noClasses().that().resideInAPackage(ROOT + ".interfaces..")
                .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".domain..", ROOT + ".infrastructure..")
                .check(MAIN);
    }

    /**
     * 除了纯文本的接口(健康检查和证书机构的域名验证)和没有内容的删除,都返回统一的 Response。
     */
    @Test
    void controllersReturnResponse() {
        methods().that().areDeclaredInClassesThat().resideInAPackage(ROOT + ".interfaces.rest.controller..")
                .and().areMetaAnnotatedWith(RequestMapping.class)
                .and().doNotHaveFullName(ROOT + ".interfaces.rest.controller.SystemController.health()")
                .and().doNotHaveFullName(
                        ROOT + ".interfaces.rest.controller.ChallengeController.answer(java.lang.String)")
                .and().areNotAnnotatedWith(DeleteMapping.class)
                .should().haveRawReturnType(Response.class)
                .check(MAIN);
    }

    /**
     * 包之间互相引用时分不清谁依赖谁,也不能单独移走。
     */
    @Test
    void packagesAreFreeOfCycles() {
        slices().matching(ROOT + ".(**)").should().beFreeOfCycles().check(MAIN);
    }

    @Test
    void enumsAreInCommon() {
        classes().that().areEnums().and().areTopLevelClasses()
                .should().resideInAPackage(ROOT + ".common.enums..")
                .check(MAIN);
    }

    @Test
    void doesNotUseRecords() {
        noClasses().should().beRecords().check(ALL);
    }
}
