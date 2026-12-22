package demo;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class ClubApplication {
    private static final Map<String, List<String>> FIELDS = Map.of(
        "clubs", List.of("name", "advisor", "description"),
        "applications", List.of("club_id", "student", "reason"),
        "members", List.of(),
        "activities", List.of("club_id", "title", "event_on", "location", "description"),
        "news", List.of("club_id", "title", "content"),
        "comments", List.of("club_id", "author", "content")
    );
    private final JdbcTemplate db;
    public ClubApplication(JdbcTemplate db) { this.db = db; }
    public static void main(String[] args) { SpringApplication.run(ClubApplication.class, args); }

    @GetMapping("/{module}")
    List<Map<String, Object>> list(@PathVariable String module) {
        fields(module);
        if (module.equals("members")) {
            return db.queryForList("""
                SELECT m.*, a.club_id,a.student FROM members m
                JOIN applications a ON m.application_id=a.id ORDER BY m.id DESC
                """);
        }
        return db.queryForList("SELECT * FROM " + module + " ORDER BY id DESC");
    }

    @PostMapping("/{module}")
    @ResponseStatus(HttpStatus.CREATED)
    void create(@PathVariable String module, @RequestBody Map<String, Object> input) {
        var columns = editable(module);
        String markers = String.join(",", Collections.nCopies(columns.size(), "?"));
        db.update("INSERT INTO " + module + " (" + String.join(",", columns) + ") VALUES (" + markers + ")",
            values(columns, input).toArray());
    }

    @PutMapping("/{module}/{id}")
    void edit(@PathVariable String module, @PathVariable long id, @RequestBody Map<String, Object> input) {
        var columns = editable(module);
        var values = values(columns, input);
        values.add(id);
        String assignments = String.join(",", columns.stream().map(column -> column + "=?").toList());
        changed(db.update("UPDATE " + module + " SET " + assignments + " WHERE id=?" + guard(module), values.toArray()), module, id);
    }

    @DeleteMapping("/{module}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable String module, @PathVariable long id) {
        editable(module);
        changed(db.update("DELETE FROM " + module + " WHERE id=?" + guard(module), id), module, id);
    }

    record Decision(Boolean approved, String opinion) {}
    @PostMapping("/applications/{id}/decision")
    @Transactional
    public void decide(@PathVariable long id, @RequestBody Decision input) {
        if (input.approved() == null) throw error(HttpStatus.BAD_REQUEST, "请选择通过或驳回");
        changed(db.update("UPDATE applications SET status=?,opinion=? WHERE id=? AND status='PENDING'",
            input.approved() ? "APPROVED" : "REJECTED", required(input.opinion(), 1500), id), "applications", id);
        if (input.approved()) db.update("INSERT INTO members (application_id) VALUES (?)", id);
    }

    @PostMapping("/members/{id}/leave")
    void leave(@PathVariable long id) {
        changed(db.update("UPDATE members SET active=FALSE WHERE id=? AND active=TRUE", id), "members", id);
    }

    private List<String> fields(String module) {
        var columns = FIELDS.get(module);
        if (columns == null) throw error(HttpStatus.NOT_FOUND, "模块不存在");
        return columns;
    }

    private List<String> editable(String module) {
        var columns = fields(module);
        if (columns.isEmpty()) throw error(HttpStatus.METHOD_NOT_ALLOWED, "成员由入社审批生成");
        return columns;
    }

    private String guard(String module) { return module.equals("applications") ? " AND status='PENDING'" : ""; }

    private ArrayList<Object> values(List<String> columns, Map<String, Object> input) {
        var result = new ArrayList<Object>();
        for (String field : columns) {
            Object value = input.get(field);
            result.add(switch (field) {
                case "club_id" -> clubId(value);
                case "event_on" -> date(value);
                case "student", "advisor", "author" -> required(value, 80);
                case "name" -> required(value, 120);
                case "title", "location" -> required(value, 150);
                case "content" -> required(value, columns.contains("author") ? 1500 : 3000);
                default -> required(value, 1500);
            });
        }
        return result;
    }

    private long clubId(Object value) {
        try {
            long id = Long.parseLong(String.valueOf(value));
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {}
        throw error(HttpStatus.BAD_REQUEST, "请选择社团");
    }

    private LocalDate date(Object value) {
        try {
            LocalDate day = LocalDate.parse(String.valueOf(value));
            if (day.getYear() >= 1000 && day.getYear() <= 9999) return day;
        } catch (DateTimeParseException ignored) {}
        throw error(HttpStatus.BAD_REQUEST, "活动日期无效");
    }

    private String required(Object value, int limit) {
        if (value instanceof String text && !text.isBlank() && text.strip().length() <= limit) return text.strip();
        throw error(HttpStatus.BAD_REQUEST, "文本长度应在 1 到 " + limit + " 之间");
    }

    private void changed(int count, String module, long id) {
        if (count != 0) return;
        if (db.queryForList("SELECT id FROM " + module + " WHERE id=?", id).isEmpty()) {
            throw error(HttpStatus.NOT_FOUND, "记录不存在");
        }
        throw error(HttpStatus.CONFLICT, "当前状态不允许此操作");
    }

    private ResponseStatusException error(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> problem(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatus()).body(Map.of("error", failure.getReason()));
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict() { return Map.of("error", "社团或申请重复、关联资料不存在，或当前记录仍被引用"); }
}
