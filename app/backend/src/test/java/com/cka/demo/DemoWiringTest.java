package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/** The real application.yaml. Without the bean there is nothing that could be asked to reset. */
@DisplayName("Demo mode as application.yaml configures it (T19)")
class DemoWiringTest {

    /** How the application builds GitHub's provider from its settings. */
    @ComponentScan(
            basePackages = "com.cka",
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.REGEX,
                            pattern = ".*\\.(ProvidersConfiguration|GitHubConfiguration)"))
    static class RealProviders {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The build and the container each set some of these, and these tests are about the shipped ones.
            .withInitializer(app -> {
                app.getEnvironment().getPropertySources().remove("systemProperties");
                app.getEnvironment().getPropertySources().remove("systemEnvironment");
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(RealProviders.class, DemoReset.class)
            .withPropertyValues(
                    "cka.provider.workitem=github", "GITHUB_ISSUES_REPOSITORY=acme/cka-demo", "GITHUB_ISSUES_TOKEN=x");

    @Test
    @DisplayName("Reset does not exist unless demo mode is turned on")
    void offByDefault() {
        context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(DemoReset.class));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "false", "yes", "1"})
    @DisplayName("Anything but true leaves it off")
    void onlyTrueTurnsItOn(String mode) {
        context.withPropertyValues("CKA_DEMO_MODE=" + mode)
                .run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(DemoReset.class));
    }

    /** Also the one place the normal database and vault paths are tried: they are not the demo's. */
    @Test
    @DisplayName("CKA_DEMO_MODE=true turns it on, and it still refuses the normal database and vault")
    void demoModeTurnsItOn() {
        context.withPropertyValues("CKA_DEMO_MODE=true").run(app -> {
            assertThat(app).hasSingleBean(DemoReset.class);
            assertThatThrownBy(() -> app.getBean(DemoReset.class).reset("acme/cka-demo"))
                    .hasMessageContaining("the database and the vault");
        });
    }

    /** Refused by the next check, which sends no request, so the one before it has passed. */
    @Test
    @DisplayName("DB_PATH and VAULT_PATH are the two paths it checks")
    void checksTheConfiguredPaths() {
        context.withPropertyValues(
                        "CKA_DEMO_MODE=true",
                        "DB_PATH=../data/demo/cka.db",
                        "VAULT_PATH=" + Path.of("../data/demo/vault").toAbsolutePath())
                .run(app -> assertThatThrownBy(
                                () -> app.getBean(DemoReset.class).reset("acme/other"))
                        .hasMessageContaining("does not name"));
    }

    @Test
    @DisplayName("The provider built from the settings is the one that is checked: the real repository is refused")
    void checksTheRepositoryTheProviderWasBuiltFor() {
        context.withPropertyValues(
                        "CKA_DEMO_MODE=true",
                        "GITHUB_ISSUES_REPOSITORY=acme/shop",
                        "DB_PATH=../data/demo/cka.db",
                        "VAULT_PATH=../data/demo/vault")
                .run(app -> {
                    var reset = app.getBean(DemoReset.class);
                    assertThatThrownBy(() -> reset.reset("acme/cka-demo"))
                            .hasMessageContaining("does not name acme/shop");
                    assertThatThrownBy(() -> reset.reset("acme/shop")).hasMessageContaining("is not named cka-demo");
                });
    }
}
