package com.cka.provider.knowledge;

import com.cka.core.PageReference;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("The Markdown vault, as a place notes are kept")
class MarkdownVaultContractTest extends KnowledgeContract {

    @TempDir
    private Path folder;

    @Override
    KnowledgeProvider provider() {
        return vaultAt("vault");
    }

    @Override
    KnowledgeProvider providerElsewhere() {
        return vaultAt("another");
    }

    private KnowledgeProvider vaultAt(String name) {
        return new MarkdownVaultKnowledgeProvider(folder.resolve(name).toString(), Clock.systemUTC());
    }

    private static Path fileOf(PageReference page) {
        return Path.of(URI.create(page.location()));
    }

    @Override
    void moveAndRename(PageReference page) throws Exception {
        var filed = Files.createDirectories(folder.resolve("vault/2026")).resolve("Renamed.md");
        Files.writeString(filed, Files.readString(fileOf(page)).replaceFirst("title: .*", "title: Renamed"));
        Files.delete(fileOf(page));
    }

    @Override
    void delete(PageReference page) throws Exception {
        Files.delete(fileOf(page));
    }

    @Override
    void becomeUnreachable() throws Exception {
        Files.move(folder.resolve("vault"), folder.resolve("unmounted"));
    }
}
