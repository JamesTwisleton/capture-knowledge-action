package com.cka.provider.workitem;

import com.cka.provider.ProviderFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class JiraConfiguration {

    @Bean
    ProviderFactory<WorkItemProvider> jira() {
        return new ProviderFactory<>(
                "jira",
                settings -> new JiraWorkItemProvider(
                        settings.getRequiredProperty("cka.workitem.jira.api-url"),
                        settings.getRequiredProperty("cka.workitem.jira.cloud-id"),
                        settings.getRequiredProperty("cka.workitem.jira.project"),
                        settings.getRequiredProperty("cka.workitem.jira.close-status"),
                        settings.getRequiredProperty("cka.workitem.jira.email"),
                        settings.getRequiredProperty("cka.workitem.jira.token")));
    }
}
