package com.cka.config;

import java.util.List;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Answers only requests addressed to one of CKA's own names; any other gets a bare 404.
 *
 * <p>This stops DNS rebinding. A hostile site can point its own name at 127.0.0.1, and the browser
 * then treats CKA as part of that site: publishing the port on loopback does not help, and no
 * cross-origin rule applies. What gives it away is the {@code Host} header, which still carries the
 * site's name and which a page cannot change.
 *
 * <p>Tomcat already chooses an application by {@code Host}, and falls back to a default when it
 * knows no such name. This lists the names and takes the fallback away. It happens before any
 * filter, and before {@code X-Forwarded-Host} is read, which a page <em>can</em> set.
 */
@Configuration
class AllowedHostsConfiguration {

    /** Not a host that exists. Tomcat insists on a name here. */
    private static final String NO_DEFAULT = "none";

    /** These always work: a browser never asks an outside name server about them. */
    private static final List<String> THIS_COMPUTER = List.of("localhost", "127.0.0.1", "[::1]");

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> onlyOwnNames(
            @Value("${cka.allowed-hosts}") List<String> alsoKnownAs) {
        return factory -> factory.addContextCustomizers(context -> {
            var host = (Host) context.getParent();
            THIS_COMPUTER.forEach(host::addAlias);
            alsoKnownAs.forEach(host::addAlias);
            ((Engine) host.getParent()).setDefaultHost(NO_DEFAULT);
        });
    }
}
