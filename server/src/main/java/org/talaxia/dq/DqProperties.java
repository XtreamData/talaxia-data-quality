package org.talaxia.dq;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The server's settings from its environment (application.yml); the ones administrators change are in Settings. */
@ConfigurationProperties("talaxia.dq")
public record DqProperties(Path dataDir, String adminUsername, String adminPassword, String secretKey, String studioUrl,
        String studioToken, String studioLink, String versionFile) {

    public String studioBase() {
        String u = studioUrl == null ? "" : studioUrl.trim();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }
}
