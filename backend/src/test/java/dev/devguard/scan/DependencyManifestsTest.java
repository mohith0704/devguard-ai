package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DependencyManifestsTest {
    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void readsInstalledDirectAndTransitiveVersions(int lockfileVersion) {
        var result = DependencyManifests.npm(bytes("""
                {"lockfileVersion":%d,"packages":{"":{"dependencies":{"direct":"^2"}},
                "node_modules/direct":{"version":"2.2.1","resolved":"https://registry.npmjs.org/direct/-/direct-2.2.1.tgz"},
                "node_modules/direct/node_modules/@scope/transitive":{"version":"1.0.0-rc.1"},
                "node_modules/bundled":{"version":"1.0.0"}}}
                """.formatted(lockfileVersion)));
        assertThat(result.gaps()).isEmpty();
        assertThat(result.coordinates()).containsExactly(
                new DependencyManifests.Coordinate("npm", "direct", "2.2.1"),
                new DependencyManifests.Coordinate("npm", "@scope/transitive", "1.0.0-rc.1"),
                new DependencyManifests.Coordinate("npm", "bundled", "1.0.0"));
    }

    @Test
    void rejectsLinksAliasesGitAndRangesButKeepsExactCoordinates() {
        var result = DependencyManifests.npm(bytes("""
                {"lockfileVersion":3,"packages":{
                "node_modules/link":{"link":true,"version":"1.0.0"},
                "node_modules/alias":{"name":"actual","version":"1.0.0"},
                "node_modules/git":{"resolved":"git+https://example.invalid/repo","version":"1.0.0"},
                "node_modules/range":{"version":"^1.0.0"},"node_modules/invalid":{"version":"1.0.0-01"},
                "node_modules/exact":{"version":"1.0.0"}}}
                """));
        assertThat(result.gaps()).containsExactly("UNRESOLVED_NPM_DEPENDENCY");
        assertThat(result.coordinates()).containsExactly(new DependencyManifests.Coordinate("npm", "exact", "1.0.0"));
    }

    @Test
    void unsupportedAndMalformedLocksAreIncomplete() {
        assertThat(DependencyManifests.npm(bytes("""
                {"lockfileVersion":1,"dependencies":{}}
                """)).gaps()).containsExactly("UNSUPPORTED_NPM_LOCK");
        assertThat(DependencyManifests.npm(bytes("""
                {"lockfileVersion":3,"packages":{},"packages":{}}
                """)).gaps()).containsExactly("INVALID_NPM_LOCK");
    }

    @Test
    void readsOnlyDirectMavenDependenciesAndFlagsUnresolvedModel() {
        var result = DependencyManifests.maven(bytes("""
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <parent><groupId>org.example</groupId></parent>
                  <dependencies>
                    <dependency><groupId>org.example</groupId><artifactId>exact</artifactId><version>1.2.Final</version></dependency>
                    <dependency><groupId>org.example</groupId><artifactId>managed</artifactId></dependency>
                    <dependency><groupId>org.example</groupId><artifactId>range</artifactId><version>[1,2)</version></dependency>
                    <dependency><groupId>org.example</groupId><artifactId>expression</artifactId><version>${project.version}</version></dependency>
                    <dependency><groupId>org.example</groupId><artifactId>snapshot</artifactId><version>4-SNAPSHOT</version></dependency>
                  </dependencies>
                  <dependencyManagement><dependencies>
                    <dependency><groupId>org.example</groupId><artifactId>managed</artifactId><version>3</version></dependency>
                  </dependencies></dependencyManagement>
                  <build><plugins><plugin><dependencies>
                    <dependency><groupId>org.example</groupId><artifactId>plugin-only</artifactId><version>3</version></dependency>
                  </dependencies></plugin></plugins></build>
                </project>
                """));
        assertThat(result.gaps()).containsExactly("UNRESOLVED_MAVEN_MODEL", "UNRESOLVED_MAVEN_DEPENDENCY");
        assertThat(result.coordinates()).containsExactly(
                new DependencyManifests.Coordinate("Maven", "org.example:exact", "1.2.Final"));
    }

    @Test
    void refusesDoctypeAndDoesNotLoadXincludeOrSchemaHints() {
        assertThat(DependencyManifests.maven(bytes("""
                <!DOCTYPE project SYSTEM "https://example.invalid/pom.dtd"><project/>
                """)).gaps()).containsExactly("INVALID_MAVEN_POM");
        var project = DependencyManifests.maven(bytes("""
                <project xmlns:xi="http://www.w3.org/2001/XInclude"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xsi:noNamespaceSchemaLocation="https://example.invalid/schema.xsd">
                  <xi:include href="https://example.invalid/dependencies.xml"/>
                </project>
                """));
        assertThat(project.coordinates()).isEmpty();
        assertThat(project.gaps()).contains("UNRESOLVED_MAVEN_MODEL");
    }

    static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
