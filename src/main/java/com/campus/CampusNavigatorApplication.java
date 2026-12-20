package com.campus;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class CampusNavigatorApplication {

    private final ObjectMapper om = new ObjectMapper();
    private List<Map<String, Object>> faculty = List.of();
    private final Map<String, List<Object>> locations = new ConcurrentHashMap<>();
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

    @GetMapping("/health")
    public String health() { return "ok"; }

    @GetMapping("/faculty")
    public List<Map<String, Object>> faculty(@RequestParam(required = false) String q) {
        if (q == null || q.isBlank()) return faculty;
        String s = q.toLowerCase();
        return faculty.stream()
            .filter(f -> (f.get("name") + " " + f.get("interests") + " " + f.get("email")).toLowerCase().contains(s))
            .toList();
    }

    @GetMapping("/locations")
    public Map<String, List<Object>> locations() { return locations; }

    /** body: [block, floor, room], e.g. ["A", 2, "A-205"] */
    @PutMapping("/locations/{id}")
    public ResponseEntity<Void> setLocation(@PathVariable String id, @RequestBody List<Object> loc,
            @RequestHeader(value = "X-Admin-Key", required = false) String key) throws IOException {
        String admin = System.getenv("ADMIN_KEY");
        if (admin != null && !admin.isBlank() && !admin.equals(key)) return ResponseEntity.status(401).build();
        if (loc.size() != 3) return ResponseEntity.badRequest().build();
        locations.put(id, loc);
        Files.createDirectories(store.toAbsolutePath().getParent());
        om.writeValue(store.toFile(), locations);
        return ResponseEntity.noContent().build();
    }

    public static void main(String[] args) { SpringApplication.run(CampusNavigatorApplication.class, args); }
}
