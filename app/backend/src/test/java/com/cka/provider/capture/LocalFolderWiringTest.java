package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

@DisplayName("The local folder as application.yaml configures it (T24)")
class LocalFolderWiringTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The container gets app/.env as its environment, and the build switches capture off.
            .withInitializer(app -> {
                app.getEnvironment().getPropertySources().remove("systemEnvironment");
                app.getEnvironment().getPropertySources().remove("systemProperties");
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            // As a real start does it, or "60s" is no Duration.
            .withInitializer(
                    app -> app.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(CapturedItems.class, () -> mock(CapturedItems.class))
            .withUserConfiguration(CaptureConfiguration.class);

    @Test
    @DisplayName("Choosing local-folder watches TRANSCRIPTS_PATH, and needs nothing from Google")
    void theConfiguredFolderIsWatched(@TempDir Path folder) {
        context.withPropertyValues("cka.provider.capture=local-folder", "TRANSCRIPTS_PATH=" + folder)
                .run(app -> assertThat(
                                app.getBean(ContentListener.class).checkHealth().detail())
                        .contains(folder.toString()));
    }

    @Test
    @DisplayName("A file is read once it has not changed for one poll interval")
    void waitsForTheInterval(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("Retro.txt"), "Priya: 142 is merged.");
        var here = context.withPropertyValues("cka.provider.capture=local-folder", "TRANSCRIPTS_PATH=" + folder);

        here.run(app -> assertThat(readsInTwoPolls(app)).isFalse());
        here.withPropertyValues("cka.capture.poll-interval=0s")
                .run(app -> assertThat(readsInTwoPolls(app)).isTrue());
    }

    private static boolean readsInTwoPolls(ApplicationContext app) {
        var watcher = app.getBean(FolderWatcher.class);
        watcher.pollOnce(_ -> {});
        watcher.pollOnce(_ -> {});
        return mockingDetails(app.getBean(CapturedItems.class)).getInvocations().stream()
                .anyMatch(call -> call.getMethod().getName().equals("remember"));
    }

    @Test
    @DisplayName("It ships switched off")
    void off() {
        context.run(app -> assertThat(app).doesNotHaveBean(ContentListener.class));
    }
}
