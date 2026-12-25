package com.cka.provider.workitem;

import com.cka.provider.ProviderFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class GitHubConfiguration {

    @Bean
    ProviderFactory<WorkItemProvider> gitHub(TrialGate trial) {
        return new ProviderFactory<>(
                "github",
                settings -> new GitHubWorkItemProvider(
                        settings.getRequiredProperty("cka.workitem.github.api-url"),
                        settings.getRequiredProperty("cka.workitem.github.repository"),
                        settings.getRequiredProperty("cka.workitem.github.token"),
                        trial));
    }
}
