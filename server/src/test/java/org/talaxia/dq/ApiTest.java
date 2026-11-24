package org.talaxia.dq;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Each test class gets its own data folder (dq.db) and a stand-in for the studio that gives one driver, H2 (the jar
 * on the test class path), at the coordinate {@link #H2}, as the real studio gives drivers.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class ApiTest {
    public static final String ADMIN_PASSWORD = "admin-test-password";
    public static final String TOKEN = "dq-test-token";
    public static final String H2 = "com.h2database:h2:2.3.232";
    static Path data;
    static HttpServer studio;
    public static volatile int driverDownloads;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) throws Exception {
        data = Files.createTempDirectory("dq-test");
        if (studio == null) {
            byte[] jar = Files.readAllBytes(Path.of(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
            studio = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            studio.createContext("/api/dq/drivers", ex -> {
                if (!("Bearer " + TOKEN).equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    answer(ex, 401, "application/json", "{\"detail\":\"Wrong or missing Data Quality token.\"}".getBytes(StandardCharsets.UTF_8), null);
                    return;
                }
                String path = ex.getRequestURI().getPath();
                if (path.equals("/api/dq/drivers")) {
                    answer(ex, 200, "application/json", "[{\"coordinate\":\"com.ibm.db2:jcc:11.5.9.0\",\"file\":\"jcc-11.5.9.0.jar\",\"size\":5}]"
                            .getBytes(StandardCharsets.UTF_8), null);
                } else if (path.equals("/api/dq/drivers/" + H2)) {
                    driverDownloads++;
                    answer(ex, 200, "application/java-archive", jar, sha);
                } else {
                    answer(ex, 404, "application/json", "{\"detail\":\"The library is in none of the library repositories.\"}".getBytes(StandardCharsets.UTF_8), null);
                }
            });
            studio.start();
        }
        r.add("talaxia.dq.data-dir", () -> data.toString());
        r.add("talaxia.dq.admin-password", () -> ADMIN_PASSWORD);
        r.add("talaxia.dq.studio-url", () -> "http://127.0.0.1:" + studio.getAddress().getPort());
        r.add("talaxia.dq.studio-token", () -> TOKEN);
    }

    static void answer(HttpExchange ex, int status, String type, byte[] body, String sha) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        if (sha != null) ex.getResponseHeaders().set("X-Sha256", sha);
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected ObjectMapper json;

    protected MockHttpSession login(String username, String password) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    protected MockHttpSession admin() throws Exception {
        return login("admin", ADMIN_PASSWORD);
    }

    /** A request with a JSON body, CSRF and the session. */
    protected ResultActions send(MockHttpServletRequestBuilder req, MockHttpSession session, Object body) throws Exception {
        req = req.session(session).with(csrf());
        if (body != null) req = req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(req);
    }

    protected JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    protected Path dataDir() {
        return data;
    }
}
