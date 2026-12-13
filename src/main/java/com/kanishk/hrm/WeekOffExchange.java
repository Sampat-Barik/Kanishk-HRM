package com.kanishk.hrm;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Separate Week-Off Exchange request workflow.
 *
 * Provisional advance-notice rule (flagged for HR confirmation):
 *   Requires at least 48 hours before the start of the earlier of
 *   proposedWorkDate and requestedLeaveDate in the configured business
 *   timezone (hrm.zone), evaluated against the server Clock. Exactly 48 hours
 *   is permitted.
 *
 * Schedule note:
 *   The current database schema has no per-employee shift or weekly-off
 *   schedule table (hr_office_hours is global only). Dates are therefore
 *   recorded as employee-proposed (scheduleValidated=false) for HR review.
 *
 * Payroll / leave note:
 *   Approving a week-off exchange does NOT automatically mark leave as paid,
 *   insert into hr_leave, alter leave balances, or create payroll adjustments.
 */
@RestController
@RequestMapping("/api/week-off-exchanges")
@Transactional
public class WeekOffExchange {
    static final String ENTITY_TYPE = "week_off_exchange";
    static final Duration MIN_ADVANCE_NOTICE = Duration.ofHours(48);
    private static final int MAX_TEXT_LENGTH = 2000;

    private static final String SELECT_MINE =
            "select w.*, coalesce(u.display_name, u.email) as reviewer_name " +
            "from hr_week_off_exchange w " +
            "left join hr_user u on u.id = w.reviewer_id ";

    private static final String SELECT_ALL =
            "select w.*, e.full_name as employee, e.employee_code, d.name as department, " +
            "coalesce(u.display_name, u.email) as reviewer_name " +
            "from hr_week_off_exchange w " +
            "join hr_employee e on e.id = w.employee_id " +
            "join hr_department d on d.id = e.department_id " +
            "left join hr_user u on u.id = w.reviewer_id ";

    private final Store s;
    private final ZoneId zone;
    private final Clock clock;

    WeekOffExchange(Store s, @Value("${hrm.zone:Asia/Kolkata}") String zone, Clock clock) {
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
        LocalDate proposedWorkDate = f.date("proposedWorkDate");
        LocalDate requestedLeaveDate = f.date("requestedLeaveDate");
        String reason = f.text("reason");
        if (reason.length() > MAX_TEXT_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reason must be 2000 characters or fewer.");
        }
        if (proposedWorkDate.equals(requestedLeaveDate)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Proposed week-off work date and requested leave date must be different dates.");
        }

        // Provisional 48-hour advance notice rule evaluated against server time
        LocalDate earliestDate = proposedWorkDate.isBefore(requestedLeaveDate)
                ? proposedWorkDate
                : requestedLeaveDate;
        Instant earliestStart = earliestDate.atStartOfDay(zone).toInstant();
        Instant now = Instant.now(clock);
        if (Duration.between(now, earliestStart).compareTo(MIN_ADVANCE_NOTICE) < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Week-off exchange requests require at least 48 hours' advance notice before the start of the earlier selected date ("
                            + earliestDate + " 00:00 " + zone.getId() + ").");
        }

        // Reject duplicate or conflicting active (PENDING / APPROVED) week-off exchange requests
        List<Map<String, Object>> exchangeConflicts = s.rows(
                "select id from hr_week_off_exchange where employee_id=? and status in ('PENDING','APPROVED') " +
                "and (proposed_work_date in (?,?) or requested_leave_date in (?,?))",
                employee, proposedWorkDate, requestedLeaveDate, proposedWorkDate, requestedLeaveDate);
        if (!exchangeConflicts.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "One or both selected dates conflict with an existing pending or approved week-off exchange request.");
        }

        // Reject conflicts with existing active (PENDING / APPROVED) ordinary leave requests
        List<Map<String, Object>> leaveConflicts = s.rows(
                "select id from hr_leave where employee_id=? and status in ('PENDING','APPROVED') " +
                "and ((start_date<=? and end_date>=?) or (start_date<=? and end_date>=?))",
                employee, proposedWorkDate, proposedWorkDate, requestedLeaveDate, requestedLeaveDate);
        if (!leaveConflicts.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "One or both selected dates overlap an existing pending or approved leave request.");
        }

        OffsetDateTime submittedAt = OffsetDateTime.ofInstant(now, zone);
        Map<String, Object> created = s.insert(
                ENTITY_TYPE,
                "employee_id,proposed_work_date,requested_leave_date,reason,status,submitted_at",
                employee, proposedWorkDate, requestedLeaveDate, reason, "PENDING", submittedAt);
        s.audit(ENTITY_TYPE, (UUID) created.get("id"), "SUBMITTED");

        Map<String, Object> loaded = s.one(SELECT_MINE + "where w.id=?", created.get("id"));
        enrich(loaded);
        return loaded;
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable UUID id) {
        Map<String, Object> existing = s.one(
                "select id, employee_id, status from hr_week_off_exchange where id=? for update", id);
        s.owner(existing.get("employeeId"));

        OffsetDateTime cancelledAt = OffsetDateTime.ofInstant(Instant.now(clock), zone);
        int updated = s.db.update(
                "update hr_week_off_exchange set status='CANCELLED', cancelled_at=? where id=? and status='PENDING'",
                cancelledAt, id);
        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Only pending week-off exchange requests can be cancelled.");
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
        s.one("select id from hr_week_off_exchange where id=? for update", id);

        String decisionNote = f == null ? null : f.optional("decisionNote");
        if (decisionNote != null && decisionNote.length() > MAX_TEXT_LENGTH) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Decision note must be 2000 characters or fewer.");
        }

        String nextStatus = "approve".equals(decision) ? "APPROVED" : "REJECTED";
        OffsetDateTime decidedAt = OffsetDateTime.ofInstant(Instant.now(clock), zone);
        UUID reviewerId = s.user();

        int updated = s.db.update(
                "update hr_week_off_exchange set status=?, reviewer_id=?, decision_note=?, decided_at=? " +
                "where id=? and status='PENDING'",
                nextStatus, reviewerId, decisionNote, decidedAt, id);
        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This week-off exchange request has already been decided or cancelled.");
        }

        s.insert("approval", "entity_type,entity_id,status,reviewer_id,actioned_at",
                ENTITY_TYPE, id, nextStatus, reviewerId, decidedAt);
        s.audit(ENTITY_TYPE, id, nextStatus);

        Map<String, Object> loaded = s.one(SELECT_ALL + "where w.id=?", id);
        enrich(loaded);
        return loaded;
    }

    private void enrich(Map<String, Object> row) {
        row.put("datesEmployeeProposed", Boolean.TRUE);
        row.put("scheduleValidated", Boolean.FALSE);
        row.put("workCompletionVerified", Boolean.FALSE);
        row.put("advanceNoticePolicy", "PROVISIONAL_48H_EARLIER_DATE_START");
        row.put("businessZone", zone.getId());
    }
}
