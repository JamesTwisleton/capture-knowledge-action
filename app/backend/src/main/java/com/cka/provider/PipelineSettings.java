package com.cka.provider;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.env.AbstractPropertyResolver;
import org.springframework.core.env.PropertyResolver;

/**
 * One version of a pipeline's settings, as its providers read them (T25). What is kept is
 * {@link #values}, which has a secret's name where the secret would be. The secret itself is looked up each
 * time it is asked for.
 */
public final class PipelineSettings extends AbstractPropertyResolver {

    private static final String PROVIDER = "cka.provider.";

    private static final List<String> PLAIN = List.of(
            PROVIDER + "capture",
            PROVIDER + "knowledge",
            PROVIDER + "llm",
            PROVIDER + "decision",
            PROVIDER + "workitem",
            "cka.vault.path",
            "cka.capture.poll-interval",
            "cka.capture.notes-wait",
            "cka.capture.recapture-deleted-notes",
            "cka.capture.google-drive.folder-id",
            "cka.capture.google-drive.client-id",
            "cka.llm.vendor",
            "cka.llm.model",
            "cka.llm.max-tokens",
            "cka.llm.timeout-seconds",
            "cka.workitem.github.api-url",
            "cka.workitem.github.repository",
            "cka.workitem.jira.api-url",
            "cka.workitem.jira.cloud-id",
            "cka.workitem.jira.project",
            "cka.workitem.jira.close-status",
            "cka.comment.include-excerpt",
            "cka.decision.trigger-phrase",
            "cka.decision.max-automatic-comments",
            "cka.jev.url",
            "cka.jev.model",
            "cka.jev.timeout-seconds");

    /** A person's address, which a version has no need to keep. It is no key: a Google Drive folder's path holds one. */
    private static final String EMAIL = "cka.workitem.jira.email";

    private static final List<String> SECRET = List.of(
            "cka.capture.google-drive.client-secret",
            "cka.capture.google-drive.refresh-token",
            "cka.llm.api-key",
            "cka.workitem.github.token",
            EMAIL,
            "cka.workitem.jira.token",
            "cka.jev.api-key");

    /** How the keys of the services CKA uses begin: Anthropic's, GitHub's, Google's and Atlassian's. */
    private static final String START = "(sk-ant-|gh[pousr]_|github_pat_|GOCSPX-|1//|ATATT)";

    /** Long enough inside other text, because a repository can be called gho_st. */
    private static final Pattern A_KEY = Pattern.compile("^" + START + "|(?<![A-Za-z0-9])" + START + "[\\w-]{16,}");

    private final Map<String, String> values;
    private final Map<String, List<String>> providers;
    private final PropertyResolver secrets;

    private PipelineSettings(
            Map<String, String> values, Map<String, List<String>> providers, PropertyResolver secrets) {
        this.providers = providers;
        this.values = Collections.unmodifiableMap(values);
        this.secrets = secrets;
    }

    /**
     * @param installation what CKA was started with
     * @param providers    the names that can be chosen for each capability. Any other is kept as
     *                     {@code unknown}, because it may be a key pasted on the wrong line
     * @throws IllegalStateException if another setting holds a secret, naming the setting and not its value
     */
    public static PipelineSettings from(PropertyResolver installation, Map<String, List<String>> providers) {
        var values = new TreeMap<String, String>();
        for (var setting : PLAIN) {
            var value = installation.getProperty(setting);
            if (setting.startsWith(PROVIDER)) {
                values.put(setting, providerName(setting, value, providers));
            } else if (value != null) {
                refuseSecret(setting, value, installation);
                values.put(setting, value);
            }
        }
        SECRET.forEach(setting -> values.put(setting, setting));
        return new PipelineSettings(values, providers, installation);
    }

    private static String providerName(String setting, String name, Map<String, List<String>> providers) {
        if (ProviderFactory.isNone(name)) {
            return "none";
        }
        return providers.getOrDefault(setting.substring(PROVIDER.length()), List.of()).stream()
                .filter(name::equalsIgnoreCase)
                .findFirst()
                .orElse("unknown");
    }

    private static void refuseSecret(String setting, String value, PropertyResolver installation) {
        if (looksLikeAKey(value, installation)) {
            throw new IllegalStateException(setting + " holds what looks like a key. CKA keeps this setting in its "
                    + "database, where no key may be. Correct it: it is in app/data/secrets/" + setting
                    + " if there is such a file, and otherwise in app/.env");
        }
    }

    private static boolean looksLikeAKey(String value, PropertyResolver installation) {
        return A_KEY.matcher(value).find()
                || SECRET.stream()
                        .filter(secret -> !secret.equals(EMAIL))
                        .map(secret -> secret(secret, installation).strip())
                        // A shorter one is no real key: perhaps a dummy value, used for several settings.
                        .anyMatch(secret -> secret.length() >= 16 && value.contains(secret));
    }

    /** Whether this is one of CKA's keys, or begins like one. No version may hold it. */
    public boolean looksLikeAKey(String value) {
        return looksLikeAKey(value, secrets);
    }

    public boolean isSecret(String setting) {
        return SECRET.contains(setting);
    }

    private static String secret(String name, PropertyResolver installation) {
        try {
            return installation.getProperty(name, "");
        } catch (IllegalArgumentException e) {
            // Without its cause, because Spring's message quotes the whole key.
            throw new IllegalStateException(name + " cannot be read: CKA cannot use a key with ${ in it");
        }
    }

    /**
     * Another version, whose secrets are looked up in the same place. A setting CKA does not have is left out, and a
     * secret is always the one of its own name: another name would send that to whichever server uses this one.
     *
     * @throws IllegalStateException as {@link #from}
     */
    public PipelineSettings with(Map<String, String> values) {
        var known = new TreeMap<String, String>();
        for (var setting : PLAIN) {
            if (setting.startsWith(PROVIDER)) {
                known.put(setting, providerName(setting, values.get(setting), providers));
            } else if (values.containsKey(setting)) {
                refuseSecret(setting, values.get(setting), secrets);
                known.put(setting, values.get(setting));
            }
        }
        SECRET.forEach(setting -> known.put(setting, setting));
        return new PipelineSettings(known, providers, secrets);
    }

    /** What is stored: the value of each setting, and the name of each secret. */
    public Map<String, String> values() {
        return values;
    }

    /**
     * Never fills in a {@code ${...}} inside a value. The settings file's were filled in before they got here,
     * and one that somebody proposes later must not be able to ask for a secret.
     */
    @Override
    public <T> T getProperty(String setting, Class<T> type) {
        if (!PLAIN.contains(setting) && !SECRET.contains(setting)) {
            throw new IllegalStateException(setting + " is not in PipelineSettings, so no version would record it");
        }
        var value = values.get(setting);
        if (value != null && SECRET.contains(setting)) {
            value = secret(value, secrets);
        }
        try {
            return value == null ? null : convertValueIfNecessary(value, type);
        } catch (ConversionException e) {
            // Without its cause, which quotes the value, and that may be a key on the wrong line.
            throw new IllegalStateException(setting + " is not a value CKA can use: a number is expected");
        }
    }

    @Override
    protected String getPropertyAsRawString(String setting) {
        return getProperty(setting, String.class);
    }
}
