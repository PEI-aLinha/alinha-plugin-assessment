// Subproject ":assessment" of the main repo's build (included automatically by
// its settings.gradle.kts). Does not build outside that checkout.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.jpa)
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(platform(libs.spring.modulith.bom))

    implementation(project(":plugin-api"))
    implementation(project(":core"))
    // Risk & Assets' public API (risk levels) ranks the roadmap (risk-assets#6); only its `api` package is used.
    implementation(project(":risk-assets"))
    // Its «api» only (TaskApi): an analyst answers the questions delegated to them as tasks (assessment#37).
    implementation(project(":organization"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.modulith.starter.core)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.jackson.module.kotlin) // RoadmapGoldenTest reads the core's stored evaluations
    // Integration tests: real core RBAC, tenant and audit beans on PostgreSQL (AssessmentTestApplication)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.oauth2.resource.server)
    testImplementation(libs.spring.boot.starter.flyway)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.flyway.postgresql)
    testRuntimeOnly(libs.postgresql) // JDBC driver for the Testcontainers database
}
