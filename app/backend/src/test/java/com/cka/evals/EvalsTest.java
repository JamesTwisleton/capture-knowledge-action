package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("The eval commands")
class EvalsTest {

    @TempDir
    Path folder;

    @Test
    @DisplayName("The held-out half is run once per version, and the tuning half as often as you like")
    void oneHeldOutRun() throws IOException {
        Files.createFile(Evals.resultsFile(folder, "jev", "model 1/prompt 2", "held-out", false));
        Files.createFile(Evals.resultsFile(folder, "jev", "model 1/prompt 2", "tuning", false));

        assertThatThrownBy(() -> Evals.resultsFile(folder, "jev", "model 1/prompt 2", "held-out", false))
                .hasMessageContaining("one held-out run");
        assertThat(Evals.resultsFile(folder, "jev", "model 1/prompt 3", "held-out", false))
                .doesNotExist();
        assertThat(Evals.resultsFile(folder, "jev", "model 1/prompt 2", "tuning", false))
                .exists();
    }

    @Test
    @DisplayName("The held-out half is run from committed code")
    void committedCode() throws IOException {
        assertThatThrownBy(() -> Evals.resultsFile(folder, "jev", "1", "held-out", true))
                .hasMessageContaining("Commit your changes first");
        assertThat(Evals.resultsFile(folder, "jev", "1", "tuning", true)).doesNotExist();
    }

    @Test
    @DisplayName("Compares only a committed sheet, and never writes over what a person has written on")
    void theBlindCheck() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        Evals.sheet(folder, SmallSet.SET, SmallSet.KEY, 60);
        assertThatThrownBy(() -> Evals.sheet(folder, SmallSet.SET, SmallSet.KEY, 60))
                .hasMessageContaining("may have your answers");

        var sheet = folder.resolve("sheet.md");
        Files.writeString(sheet, Files.readString(sheet).replace("Answer: ", "Answer: none"));
        assertThatThrownBy(() -> Evals.compare(folder, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("Commit the sheet first");
        assertThat(folder.resolve("agreement.md")).doesNotExist();

        commit();
        Evals.compare(folder, SmallSet.SET, SmallSet.KEY);
        assertThat(folder.resolve("agreement.md")).content().contains("4 passages compared, 3 answered differently");
        assertThatThrownBy(() -> Evals.compare(folder, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("may have your answers");
    }

    @Test
    @DisplayName("Knows a new, changed or committed file apart, in Git itself")
    void uncommittedFiles() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        var sheet = Files.writeString(folder.resolve("sheet.md"), "Answer: ");
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isTrue();
        assertThat(Evals.hasUncommitted(folder, ".", ":!sheet.md")).isFalse();
        commit();
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isFalse();
        Files.writeString(sheet, "Answer: 1");
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isTrue();
    }

    private void commit() throws IOException, InterruptedException {
        var repository = folder.toString();
        Evals.git("-C", repository, "add", ".");
        Evals.git("-C", repository, "-c", "user.name=a", "-c", "user.email=a@example.com", "commit", "-m", "Sheet");
    }
}
