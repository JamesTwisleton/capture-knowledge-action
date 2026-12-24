package com.cka.provider;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

/**
 * What a pipeline gets when its setting names no provider. Every use fails with the reason, so each meeting
 * fails at that step, its reason is shown wherever failures are, and the rest of CKA works.
 */
public final class UnknownProvider {

    private UnknownProvider() {}

    /** @param reason what is wrong and what can be chosen instead */
    public static <P extends Provider> P of(Class<P> type, String reason) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("checkHealth")) {
                return ProviderHealth.down(reason);
            }
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(reason, args);
            }
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            throw new IllegalStateException(reason);
        }));
    }
}
