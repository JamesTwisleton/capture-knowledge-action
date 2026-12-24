package com.cka.provider.knowledge;

import com.cka.provider.ProviderFactory;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MarkdownVaultConfiguration {

    @Bean
    ProviderFactory<KnowledgeProvider> markdownVault(Clock clock) {
        return new ProviderFactory<>(
                "markdown-vault",
                settings -> new MarkdownVaultKnowledgeProvider(settings.getRequiredProperty("cka.vault.path"), clock));
    }
}
