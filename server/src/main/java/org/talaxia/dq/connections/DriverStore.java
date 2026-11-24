package org.talaxia.dq.connections;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Driver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.talaxia.dq.DqProperties;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * JDBC drivers, reused from the studio (an administrator uploads vendor drivers once, in the Ops Center): fetched from
 * the studio's /api/dq/drivers with the shared token, their SHA-256 checked, kept in the data folder (drivers/), and
 * each loaded in its own class loader so two versions of a driver never meet.
 */
@Service
public class DriverStore {
    private static final Logger log = LoggerFactory.getLogger(DriverStore.class);
    public static final String COORDINATE = "[A-Za-z0-9._-]+:[A-Za-z0-9._-]+:[A-Za-z0-9._-]+";

    /** What the studio says about its uploaded drivers, or why it could not be asked. */
    public record StudioDrivers(boolean ok, String message, List<String> uploaded) {
    }

    private final DqProperties props;
    private final ObjectMapper json;
    private final Path cache;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, URLClassLoader> loaders = new ConcurrentHashMap<>();

    public DriverStore(DqProperties props, ObjectMapper json) {
        this.props = props;
        this.json = json;
        this.cache = props.dataDir().resolve("drivers");
    }

    /** Where a driver's jar is kept: drivers/group/artifact/version/artifact-version.jar. */
    public Path file(String coordinate) {
        String[] g = check(coordinate).split(":");
        return cache.resolve(g[0]).resolve(g[1]).resolve(g[2]).resolve(g[1] + "-" + g[2] + ".jar");
    }

    public boolean cached(String coordinate) {
        return Files.isRegularFile(file(coordinate));
    }

    public List<String> cachedDrivers() {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(cache)) return out;
        try (Stream<Path> s = Files.walk(cache, 4)) {
            s.filter(p -> p.toString().endsWith(".jar")).forEach(p -> {
                Path rel = cache.relativize(p);
                if (rel.getNameCount() == 4) out.add(rel.getName(0) + ":" + rel.getName(1) + ":" + rel.getName(2));
            });
        } catch (IOException e) {
            // an empty list then
        }
        out.sort(null);
        return out;
    }

    /** The studio's uploaded drivers (the ones no public repository has). */
    public StudioDrivers studio() {
        if (!tokenSet()) return new StudioDrivers(false, noToken(), List.of());
        try {
            HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(URI.create(props.studioBase() + "/api/dq/drivers"))
                    .header("Authorization", "Bearer " + props.studioToken().trim()).timeout(Duration.ofSeconds(20)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() != 200) return new StudioDrivers(false, refused(r), List.of());
            List<String> out = new ArrayList<>();
            for (JsonNode d : json.readTree(r.body())) out.add(d.path("coordinate").asText());
            return new StudioDrivers(true, null, out);
        } catch (IOException e) {
            return new StudioDrivers(false, unreachable(), List.of());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new StudioDrivers(false, unreachable(), List.of());
        }
    }

    /** The driver's jar, fetched from the studio the first time. */
    public synchronized Path jar(String coordinate) {
        Path target = file(coordinate);
        if (Files.isRegularFile(target)) return target;
        if (!tokenSet()) throw new IllegalStateException(noToken());
        HttpResponse<byte[]> r;
        try {
            r = http.send(HttpRequest.newBuilder(URI.create(props.studioBase() + "/api/dq/drivers/" + URLEncoder.encode(coordinate, StandardCharsets.UTF_8)))
                    .header("Authorization", "Bearer " + props.studioToken().trim()).timeout(Duration.ofMinutes(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new IllegalStateException(unreachable());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(unreachable());
        }
        if (r.statusCode() == 404) throw new IllegalStateException("The studio has no driver " + coordinate + ": " + detail(r));
        if (r.statusCode() != 200) throw new IllegalStateException(refused(r));
        String expected = r.headers().firstValue("X-Sha256").orElse("");
        String actual = sha256(r.body());
        if (!expected.isBlank() && !expected.equalsIgnoreCase(actual)) {
            throw new IllegalStateException("The driver " + coordinate + " arrived damaged (its SHA-256 does not match): try again.");
        }
        try {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "driver", ".part");
            Files.write(tmp, r.body());
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(target.resolveSibling(target.getFileName() + ".sha256"), actual + "\n");
        } catch (IOException e) {
            throw new IllegalStateException("The driver " + coordinate + " could not be kept in " + target.getParent() + ": " + e.getMessage());
        }
        log.info("Driver {} fetched from the studio ({} bytes).", coordinate, r.body().length);
        return target;
    }

    /** A new instance of the driver class, from the driver's own class loader. */
    public Driver driver(String coordinate, String driverClass) {
        Path jar = jar(coordinate);
        URLClassLoader loader = loaders.computeIfAbsent(coordinate, c -> {
            try {
                return new URLClassLoader("driver " + c, new URL[] {jar.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
            } catch (IOException e) {
                throw new IllegalStateException("The driver " + c + " could not be opened: " + e.getMessage());
            }
        });
        try {
            Object d = Class.forName(driverClass, true, loader).getDeclaredConstructor().newInstance();
            if (!(d instanceof Driver driver)) throw new IllegalArgumentException(driverClass + " is not a JDBC driver (java.sql.Driver).");
            return driver;
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("The driver " + coordinate + " has no class " + driverClass + ".");
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalArgumentException("The driver class " + driverClass + " could not be loaded: " + e);
        }
    }

    static String check(String coordinate) {
        if (coordinate == null || !coordinate.matches(COORDINATE) || coordinate.contains("..")) {
            throw new IllegalArgumentException("A driver is named by its Maven coordinate, group:artifact:version.");
        }
        return coordinate;
    }

    private boolean tokenSet() {
        return props.studioToken() != null && !props.studioToken().isBlank();
    }

    private static String noToken() {
        return "Data Quality cannot fetch drivers from the studio: TALAXIA_DQ_TOKEN is not set (the same value in the studio's .env and Data Quality's).";
    }

    private String unreachable() {
        return "The studio is not reachable at " + props.studioBase() + " to fetch the driver: is it running?";
    }

    private String refused(HttpResponse<byte[]> r) {
        if (r.statusCode() == 401) return "The studio refused Data Quality's token: TALAXIA_DQ_TOKEN differs between the two .env files.";
        if (r.statusCode() == 404) return "The studio does not let Data Quality in: set TALAXIA_DQ_TOKEN in the studio's .env (version 0.44.0 or later).";
        return "The studio answered " + r.statusCode() + ": " + detail(r);
    }

    private String detail(HttpResponse<byte[]> r) {
        try {
            return json.readTree(r.body()).path("detail").asText("no reason given");
        } catch (IOException e) {
            return "no reason given";
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
