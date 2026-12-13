package com.kanishk.hrm;

import java.sql.Time;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Partial-Day and Full-Day Work-From-Home (WFH) request and HR review workflow.
 *
 * Advance-notice rules:
 *   - PARTIAL_DAY: Enforces at least 48 hours' advance notice using server Clock,
 *     measured to workDate + startTime in hrm.zone (exact 48 hours permitted).
 *     Flagged as provisional pending HR confirmation of the anchor.
 *   - FULL_DAY: No advance-notice deadline is enforced because HR has not yet
 *     confirmed the full-day deadline or shift-start policy.
 *
 * Scope note:
 *   This workflow manages request submission and HR approval only. It does NOT
 *   modify clock-in/out, attendance classification, leave balances, timesheets,
 *   or payroll calculations.
 */
@RestController
@RequestMapping("/api/wfh-requests")
@Transactional
public class WfhRequest {
    static final String ENTITY_TYPE = "wfh_request";
    static final Duration MIN_PARTIAL_ADVANCE_NOTICE = Duration.ofHours(48);
    private static final int MAX_TEXT_LENGTH = 2000;
    private static final DateTimeFormatter TIME_HM = DateTimeFormatter.ofPattern("HH:mm");

    private static final String SELECT_MINE =
            "select w.*, coalesce(u.display_name, u.email) as reviewer_name " +
            "from hr_wfh_request w " +
            "left join hr_user u on u.id = w.reviewer_id ";

    private static final String SELECT_ALL =
            "select w.*, e.full_name as employee, e.employee_code, d.name as department, " +
            "coalesce(u.display_name, u.email) as reviewer_name " +
            "from hr_wfh_request w " +
            "join hr_employee e on e.id = w.employee_id " +
            "join hr_department d on d.id = e.department_id " +
            "left join hr_user u on u.id = w.reviewer_id ";

    private final Store s;
    private final ZoneId zone;
    private final Clock clock;

    WfhRequest(Store s, @Value("${hrm.zone:Asia/Kolkata}") String zone, Clock clock) {
        this.s = s;
        this.zone = ZoneId.of(zone);
        this.clock = clock;
    }

    @GetMapping
    public List<Map<String, Object>> mine() {
        List<Map<String, Object>> list = s.rows(
                SELECT_MINE + "where w.employee_id=? order by w.submitted_at desc",
                s.employee());
        list.forEach(this::enrich);
        return list;
    }

    @GetMapping("/all")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public List<Map<String, Object>> all() {
        List<Map<String, Object>> list = s.rows(SELECT_ALL + "order by w.submitted_at desc");
        list.forEach(this::enrich);
        return list;
    }

    @PostMapping
    public Map<String, Object> submit(@RequestBody Fields f) {
        s.lockEmployee();
        UUID employee = s.employee();

        String requestType = f.choice("requestType", "PARTIAL_DAY", "FULL_DAY");
        LocalDate workDate = f.date("workDate");
        String reason = f.text("reason");
        if (reason.length() > MAX_TEXT_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reason must be 2000 characters or fewer.");
        }

        LocalTime startTime = null;
        LocalTime endTime = null;
        Instant now = Instant.now(clock);

        if ("PARTIAL_DAY".equals(requestType)) {
            startTime = parseTime(f, "startTime");
            endTime = parseTime(f, "endTime");
            if (!endTime.isAfter(startTime)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Partial-day WFH end time must be after start time.");
            }
            Instant requestedStart = ZonedDateTime.of(workDate, startTime, zone).toInstant();
            if (Duration.between(now, requestedStart).compareTo(MIN_PARTIAL_ADVANCE_NOTICE) < 0) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Partial-day WFH requests require at least 48 hours' advance notice before the requested remote start ("
                                + workDate + " " + startTime.format(TIME_HM) + " " + zone.getId() + ").");
            }
        } else {
            if (f.optional("startTime") != null || f.optional("endTime") != null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Full-day WFH requests must not include startTime or endTime.");
            }
        }

        // Overlap checks against active (PENDING / APPROVED) WFH requests on the same date
        List<Map<String, Object>> existingOnDate = s.rows(
                "select id, request_type, start_time, end_time from hr_wfh_request " +
                "where employee_id=? and work_date=? and status in ('PENDING','APPROVED')",
                employee, workDate);
        for (Map<String, Object> ex : existingOnDate) {
            String exType = String.valueOf(ex.get("requestType"));
            if ("FULL_DAY".equals(requestType) || "FULL_DAY".equals(exType)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A pending or approved WFH request already exists for " + workDate + ".");
            }
            LocalTime exStart = toLocalTime(ex.get("startTime"));
            LocalTime exEnd = toLocalTime(ex.get("endTime"));
            if (exStart != null && exEnd != null && exStart.isBefore(endTime) && exEnd.isAfter(startTime)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Requested partial-day WFH window overlaps an existing pending or approved WFH request on " + workDate + ".");
            }
        }

        // Conflict check against active (PENDING / APPROVED) ordinary leave requests
        List<Map<String, Object>> leaveConflicts = s.rows(
                "select id from hr_leave where employee_id=? and status in ('PENDING','APPROVED') " +
                "and start_date<=? and end_date>=?",
                employee, workDate, workDate);
        if (!leaveConflicts.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Selected WFH date overlaps an existing pending or approved leave request.");
        }

        OffsetDateTime submittedAt = OffsetDateTime.ofInstant(now, zone);
        Map<String, Object> created = s.insert(
                ENTITY_TYPE,
                "employee_id,request_type,work_date,start_time,end_time,reason,status,submitted_at",
                employee, requestType, workDate, startTime, endTime, reason, "PENDING", submittedAt);
        s.audit(ENTITY_TYPE, (UUID) created.get("id"), "SUBMITTED");

        Map<String, Object> loaded = s.one(SELECT_MINE + "where w.id=?", created.get("id"));
        enrich(loaded);
        return loaded;
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable UUID id) {
        Map<String, Object> existing = s.one(
                "select id, employee_id, status from hr_wfh_request where id=? for update", id);
        s.owner(existing.get("employeeId"));

        OffsetDateTime cancelledAt = OffsetDateTime.ofInstant(Instant.now(clock), zone);
        int updated = s.db.update(
                "update hr_wfh_request set status='CANCELLED', cancelled_at=? where id=? and status='PENDING'",
                cancelledAt, id);
        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Only pending WFH requests can be cancelled.");
        }

        s.audit(ENTITY_TYPE, id, "CANCELLED");
        Map<String, Object> loaded = s.one(SELECT_MINE + "where w.id=?", id);
        enrich(loaded);
        return loaded;
    }

    @PostMapping("/{id}/{decision:approve|reject}")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> review(
            @PathVariable UUID id,
            @PathVariable String decision,
            @RequestBody(required = false) Fields f) {
        s.one("select id from hr_wfh_request where id=? for update", id);

        String decisionNote = f == null ? null : f.optional("decisionNote");
        if (decisionNote != null && decisionNote.length() > MAX_TEXT_LENGTH) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Decision note must be 2000 characters or fewer.");
        }

        String nextStatus = "approve".equals(decision) ? "APPROVED" : "REJECTED";
        OffsetDateTime decidedAt = OffsetDateTime.ofInstant(Instant.now(clock), zone);
        UUID reviewerId = s.user();

        int updated = s.db.update(
                "update hr_wfh_request set status=?, reviewer_id=?, decision_note=?, decided_at=? " +
                "where id=? and status='PENDING'",
                nextStatus, reviewerId, decisionNote, decidedAt, id);
        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This WFH request has already been decided or cancelled.");
        }

        s.insert("approval", "entity_type,entity_id,status,reviewer_id,actioned_at",
                ENTITY_TYPE, id, nextStatus, reviewerId, decidedAt);
        s.audit(ENTITY_TYPE, id, nextStatus);

        Map<String, Object> loaded = s.one(SELECT_ALL + "where w.id=?", id);
        enrich(loaded);
        return loaded;
    }

    private LocalTime parseTime(Fields f, String key) {
        String raw = f.text(key);
        try {
            return LocalTime.parse(raw);
        } catch (DateTimeParseException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid time format for " + key + " (expected HH:mm).");
        }
    }

    private static LocalTime toLocalTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalTime) return (LocalTime) value;
        if (value instanceof Time) return ((Time) value).toLocalTime();
        return LocalTime.parse(String.valueOf(value));
    }

    private void enrich(Map<String, Object> row) {
        LocalTime start = toLocalTime(row.get("startTime"));
        LocalTime end = toLocalTime(row.get("endTime"));
        row.put("startTime", start == null ? null : start.format(TIME_HM));
        row.put("endTime", end == null ? null : end.format(TIME_HM));
        boolean isPartial = "PARTIAL_DAY".equals(row.get("requestType"));
        row.put("advanceNoticePolicy", isPartial
                ? "PROVISIONAL_48H_PARTIAL_START"
                : "UNCONFIRMED_FULL_DAY_DEADLINE");
        row.put("attendanceEnforcementActive", Boolean.FALSE);
        row.put("businessZone", zone.getId());
    }
}
