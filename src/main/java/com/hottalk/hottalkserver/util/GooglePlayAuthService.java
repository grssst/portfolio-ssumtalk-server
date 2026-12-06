package com.hottalk.hottalkserver.util;

import com.google.auth.oauth2.GoogleCredentials;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Collections;

@Service
public class GooglePlayAuthService {

    private static final String SCOPE_ANDROID_PUBLISHER = "https://www.googleapis.com/auth/androidpublisher";
    public String getAccessToken() {
        try {
            GoogleCredentials credentials = GoogleCredentials.getApplicationDefault()
                    .createScoped(Collections.singletonList(SCOPE_ANDROID_PUBLISHER));
            credentials.refreshIfExpired();
            return credentials.getAccessToken().getTokenValue();
        } catch (IOException e) {
            throw new RuntimeException("Failed to load service account credentials.", e);
        }
    }
}