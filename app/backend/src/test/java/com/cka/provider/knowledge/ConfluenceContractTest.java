package com.cka.provider.knowledge;

import com.cka.core.PageReference;
import java.time.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;

@DisplayName("Confluence, as a place notes are kept")
class ConfluenceContractTest extends KnowledgeContract {

    private FakeConfluence confluence;

    @BeforeEach
    void start() throws Exception {
        confluence = new FakeConfluence();
    }

    @AfterEach
    void stop() {
        confluence.close();
    }

    @Override
    KnowledgeProvider provider() {
        return in("CKA");
    }

    @Override
    KnowledgeProvider providerElsewhere() {
        return in("OPS");
    }

    private KnowledgeProvider in(String space) {
        return new ConfluenceKnowledgeProvider(
                confluence.url(),
                FakeConfluence.CLOUD_ID,
                space,
                "cka@example.com",
                TOKEN,
                new ConfluencePage(false),
                false,
                Clock.systemUTC());
    }

    @Override
    void moveAndRename(PageReference page) {
        confluence.pages.get(page.id()).put("title", "Renamed");
        confluence.pages.get(page.id()).put("spaceId", "102");
    }

    @Override
    void delete(PageReference page) {
        confluence.pages.get(page.id()).put("status", "trashed");
    }

    @Override
    void becomeUnreachable() {
        confluence.failWith(502, "No route for " + confluence.authorizations.getLast() + " " + TOKEN);
    }
}
