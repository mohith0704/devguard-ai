package dev.devguard.scan;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReadinessController {
    private final DataSource dataSource;

    ReadinessController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @GetMapping("/api/v1/ready")
    ResponseEntity<Readiness> ready() {
        try (var connection = dataSource.getConnection()) {
            if (connection.isValid(2)) {
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Readiness("ready"));
            }
        } catch (SQLException unavailable) {
            // Connection exceptions may include credentials or infrastructure details.
        }
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).body(new Readiness("unavailable"));
    }

    record Readiness(String status) {}
}
