package com.cka.provider;

import java.util.function.Function;
import org.springframework.core.env.PropertyResolver;

/**
 * One implementation that a pipeline can choose, declared as a bean by its own package. It is registered
 * whether or not it is chosen, so one can be chosen later, or twice with different settings.
 *
 * @param name   what {@code cka.provider.<capability>} says to choose it
 * @param create builds it from the settings it needs. Fails with what to set if one is missing, and
 *               never with the value of a secret
 */
public record ProviderFactory<P extends Provider>(String name, Function<PropertyResolver, P> create) {

    /** Whether what {@code cka.provider.<capability>} says is that there should be no provider. */
    public static boolean isNone(String name) {
        return name == null || name.isBlank() || name.equalsIgnoreCase("none");
    }
}
