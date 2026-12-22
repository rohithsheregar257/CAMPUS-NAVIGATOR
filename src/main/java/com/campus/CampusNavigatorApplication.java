package com.campus;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class CampusNavigatorApplication {

    public record Login(String role, String id, String password) {}
    public record Session(String id, String name, String role, long expires) {}

    private static final long TTL_MS = 8L * 60 * 60 * 1000;
    private static final Pattern USN = Pattern.compile("^[0-9][A-Za-z]{2}[0-9]{2}[A-Za-z]{2,3}[0-9]{3}$");

    private final ObjectMapper om = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, List<Object>> locations = new ConcurrentHashMap<>();
    private List<Map<String, Object>> faculty = List.of();
    private final Path store = Path.of(
        System.getenv().getOrDefault("DATA_DIR", System.getProperty("java.io.tmpdir")), "locations.json");

    @PostConstruct
    void load() throws IOException {
        try (InputStream in = new ClassPathResource("faculty.json").getInputStream()) {
            faculty = om.readValue(in, new TypeReference<List<Map<String, Object>>>() {});
        }
        if (Files.exists(store)) {
            locations.putAll(om.readValue(store.toFile(), new TypeReference<Map<String, List<Object>>>() {}));
        }
    }

    // ---------- helpers ----------
    private Session auth(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7);
        Session s = sessions.get(token);
        if (s != null && s.expires() < System.currentTimeMillis()) { sessions.remove(token); return null; }
        return s;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(
            a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String env(String k) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? null : v;
    }

    // ---------- login ----------
    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(@RequestBody Login in) throws InterruptedException {
        String id = in.id() == null ? "" : in.id().trim();
        String pw = in.password() == null ? "" : in.password();
        long exp = System.currentTimeMillis() + TTL_MS;
        Session s = null;

        if ("lecturer".equals(in.role())) {
            String secret = env("LECTURER_PASSWORD");
            if (secret == null) return ResponseEntity.status(503).body(Map.of("error", "Lecturer login is not configured"));
            for (Map<String, Object> f : faculty) {
                if (id.equalsIgnoreCase((String) f.get("email")) && same(secret, pw)) {
                    s = new Session((String) f.get("email"), (String) f.get("name"), "lecturer", exp);
                    break;
                }
            }
        } else if ("student".equals(in.role()) && USN.matcher(id).matches()) {
            String code = env("STUDENT_PASSWORD");
            if (code == null || same(code, pw)) s = new Session(id.toUpperCase(), "Student " + id.toUpperCase(), "student", exp);
        }

        if (s == null) {
            Thread.sleep(600); // slows down password guessing
            return ResponseEntity.status(401).body(Map.of("error", "Invalid login details"));
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        sessions.put(token, s);
        return ResponseEntity.ok(Map.of("token", token, "name", s.name(), "role", s.role()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestHeader(value = "Authorization", required = false) String h) {
        if (h != null && h.startsWith("Bearer ")) sessions.remove(h.substring(7));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, String>> me(@RequestHeader(value = "Authorization", required = false) String h) {
        Session s = auth(h);
        if (s == null) return ResponseEntity.status(401).build();
        return ResponseEntity.ok(Map.of("name", s.name(), "role", s.role()));
    }

    @GetMapping("/health")
    public String health() { return "ok"; }

    // ---------- read-only data: students and lecturers ----------
    @GetMapping("/faculty")
    public ResponseEntity<List<Map<String, Object>>> faculty(
            @RequestParam(required = false) String q,
            @RequestHeader(value = "Authorization", required = false) String h) {
        if (auth(h) == null) return ResponseEntity.status(401).build();
        if (q == null || q.isBlank()) return ResponseEntity.ok(faculty);
        String s = q.toLowerCase();
        return ResponseEntity.ok(faculty.stream()
            .filter(f -> (f.get("name") + " " + f.get("interests") + " " + f.get("email")).toLowerCase().contains(s))
            .toList());
    }

    @GetMapping("/locations")
    public ResponseEntity<Map<String, List<Object>>> locations(
            @RequestHeader(value = "Authorization", required = false) String h) {
        if (auth(h) == null) return ResponseEntity.status(401).build();
        return ResponseEntity.ok(locations);
    }

    // ---------- write access: lecturers only ----------
    /** body: [block, floor, room], e.g. ["A", 2, "A-205"] */
    @PutMapping("/locations/{id}")
    public ResponseEntity<Void> setLocation(@PathVariable String id, @RequestBody List<Object> loc,
            @RequestHeader(value = "Authorization", required = false) String h) throws IOException {
        Session s = auth(h);
        if (s == null) return ResponseEntity.status(401).build();
        if (!"lecturer".equals(s.role())) return ResponseEntity.status(403).build();
        if (loc.size() != 3) return ResponseEntity.badRequest().build();
        locations.put(id, loc);
        Files.createDirectories(store.toAbsolutePath().getParent());
        om.writeValue(store.toFile(), locations);
        return ResponseEntity.noContent().build();
    }

    public static void main(String[] args) { SpringApplication.run(CampusNavigatorApplication.class, args); }
}
