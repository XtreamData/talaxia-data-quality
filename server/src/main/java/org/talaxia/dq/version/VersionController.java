package org.talaxia.dq.version;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.talaxia.dq.DqProperties;
import org.talaxia.dq.settings.Settings;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * What the sign-in page and About show, before signing in: the installation name, the server's version (from the
 * version file written into its Docker image; "dev" otherwise) and the Java it runs on.
 *
 * <pre>
 * GET /api/instance   {name, studioLink}
 * GET /api/version    {version, commit, tag, builtAt, java}
 * </pre>
 */
@RestController
public class VersionController {
    private final Map<String, Object> version;
    private final Settings settings;
    private final DqProperties props;

    public VersionController(DqProperties props, ObjectMapper json, Settings settings) {
        this.settings = settings;
        this.props = props;
        Map<String, Object> v = new LinkedHashMap<>();
        if (props.versionFile() != null && !props.versionFile().isBlank() && Files.exists(Path.of(props.versionFile()))) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> read = json.readValue(Path.of(props.versionFile()).toFile(), Map.class);
                v.putAll(read);
            } catch (IOException e) {
                // unknown
            }
        }
        v.putIfAbsent("version", "dev");
        v.putIfAbsent("commit", "unknown");
        v.put("java", Runtime.version().feature() + "." + Runtime.version().interim() + "." + Runtime.version().update());
        this.version = java.util.Collections.unmodifiableMap(v);
    }

    @GetMapping("/api/version")
    public Map<String, Object> version() {
        return version;
    }

    @GetMapping("/api/instance")
    public Map<String, Object> instance() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", settings.text("instanceName"));
        out.put("studioLink", props.studioLink() == null ? "" : props.studioLink());
        return out;
    }
}
