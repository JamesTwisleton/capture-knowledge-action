package com.cka.provider.capture;

import com.cka.provider.ProviderFactory;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.drive.Drive;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.UserCredentials;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Duration;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertyResolver;

/**
 * Google Drive as something a pipeline can choose: the credential, the Drive client built on it, and the watcher of
 * one folder. Nothing here calls Google.
 */
@Configuration
class GoogleDriveConfiguration {

    @Bean
    ProviderFactory<ContentListener> googleDrive(CapturedItems captured) {
        return new ProviderFactory<>(
                "google-drive",
                settings -> new FolderWatcher(
                        new GoogleMeetSource(
                                new GoogleDriveRecordingFolder(
                                        drive(credentials(settings)),
                                        settings.getProperty("cka.capture.google-drive.folder-id")),
                                duration(settings, "cka.capture.notes-wait")),
                        captured,
                        duration(settings, "cka.capture.poll-interval")));
    }

    private static Duration duration(PropertyResolver settings, String name) {
        return DurationStyle.detectAndParse(settings.getRequiredProperty(name));
    }

    /**
     * A refresh token and the client that issued it, which together mint access tokens for as
     * long as the token stays valid. {@link UserCredentials} refreshes silently when one
     * expires, which is the whole reason consent is a one-time thing.
     */
    private static UserCredentials credentials(PropertyResolver settings) {
        return UserCredentials.newBuilder()
                .setClientId(required(settings, "cka.capture.google-drive.client-id", "GOOGLE_CLIENT_ID"))
                .setClientSecret(required(settings, "cka.capture.google-drive.client-secret", "GOOGLE_CLIENT_SECRET"))
                .setRefreshToken(required(settings, "cka.capture.google-drive.refresh-token", "GOOGLE_REFRESH_TOKEN"))
                .build();
    }

    private static Drive drive(UserCredentials credentials) {
        var timeout = (int) Duration.ofSeconds(30).toMillis();
        return new Drive.Builder(transport(), GsonFactory.getDefaultInstance(), request -> {
                    new HttpCredentialsAdapter(credentials).initialize(request);
                    // So that a hung connection delays the next poll by seconds, not
                    // for as long as the network cares to wait.
                    request.setConnectTimeout(timeout);
                    request.setReadTimeout(timeout);
                })
                .setApplicationName("Capture-Knowledge-Action")
                .build();
    }

    private static HttpTransport transport() {
        try {
            return GoogleNetHttpTransport.newTrustedTransport();
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Java cannot set up a secure connection to Google", e);
        }
    }

    private static String required(PropertyResolver settings, String property, String variable) {
        var value = settings.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("No Google Drive credential: run app/setup.sh, or set " + property + " or "
                    + variable + ". CKA_PROVIDER_CAPTURE=none starts the stack without capture.");
        }
        return value;
    }
}
