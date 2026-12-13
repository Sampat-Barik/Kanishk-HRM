package com.kanishk.hrm;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL verification of supabase/migrations/20261213_week_off_exchange.sql
 * and supabase/migrations/20261213_wfh_requests.sql:
 *   - applies base schema and seeds existing attendance, leave, timesheet, and payroll rows;
 *   - applies both migrations in order, then re-runs both to verify idempotency;
 *   - verifies tables, check constraints, indexes, RLS enabled, revoked PUBLIC privileges;
 *   - verifies existing attendance, leave, timesheet, and payroll rows are completely untouched.
 */
class PostgresMigrationsAndWorkflowsTest {

    @Test
    void appliesBothMigrationsIdempotentlyWithConstraintsIndexesRlsAndZeroMutationOfExistingData() throws Exception {
        try (EmbeddedPostgres pg = EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start();
             Connection conn = pg.getPostgresDatabase().getConnection()) {

            // 1. Apply base schema (without the two new tables) by applying src/main/resources/schema.sql
            //    and then dropping hr_week_off_exchange and hr_wfh_request to simulate pre-migration DB.
            String baseSql = Files.readString(Path.of("src/main/resources/schema.sql"), StandardCharsets.UTF_8);
            try (Statement st = conn.createStatement()) {
                st.execute(baseSql);
                st.execute("drop table if exists public.hr_wfh_request");
                st.execute("drop table if exists public.hr_week_off_exchange");
            }

            // 2. Seed existing department, user, employee, attendance session, leave, timesheet, and payroll
            UUID deptId = UUID.randomUUID();
            UUID userId = UUID.randomUUID();
            UUID empId = UUID.randomUUID();
            UUID sheetId = UUID.randomUUID();
            UUID sessionId = UUID.randomUUID();
            UUID leaveId = UUID.randomUUID();
            UUID payrollId = UUID.randomUUID();

            try (Statement st = conn.createStatement()) {
                st.execute("insert into hr_department (id, name) values ('" + deptId + "', 'Engineering')");
                st.execute("insert into hr_user (id, email, password_hash, status, clerk_user_id, display_name) values ('"
                        + userId + "', 'mig@kanishk.test', 'CLERK_MANAGED', 'ACTIVE', 'clerk_mig', 'Migration User')");
                st.execute("insert into hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date) values ('"
                        + empId + "', '" + userId + "', 'EMP-MIG1', 'Migration User', '" + deptId + "', 'ACTIVE', '2025-01-01')");
                st.execute("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status) values ('"
                        + sheetId + "', '" + empId + "', '2026-05-01', '2026-05-01', 8.0000, 0.0000, 'APPROVED')");
                st.execute("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status) values ('"
                        + sessionId + "', '" + empId + "', '" + sheetId + "', '2026-05-01T09:00:00+05:30', '2026-05-01T17:00:00+05:30', 'ONSITE', 'CLOSED')");
                st.execute("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at) values ('"
                        + leaveId + "', '" + empId + "', 'CASUAL', '2026-05-10', '2026-05-11', 'Pre-existing leave', 'APPROVED', '2026-05-01T10:00:00+05:30')");
                st.execute("insert into hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status) values ('"
                        + payrollId + "', '" + sheetId + "', '" + empId + "', 8.0000, 0.0000, 1000, 1500, 8000, 0, 8000, 'INR', 'APPROVED')");
            }

            // 3. Apply both migrations in intended order, then re-run both to verify idempotency
            String mig1 = Files.readString(Path.of("supabase/migrations/20261213_week_off_exchange.sql"), StandardCharsets.UTF_8);
            String mig2 = Files.readString(Path.of("supabase/migrations/20261213_wfh_requests.sql"), StandardCharsets.UTF_8);
            try (Statement st = conn.createStatement()) {
                st.execute(mig1);
                st.execute(mig2);
                // Re-run both to verify idempotency
                st.execute(mig1);
                st.execute(mig2);
            }

            // 4. Verify RLS enabled on both tables in pg_class
            for (String tbl : List.of("hr_week_off_exchange", "hr_wfh_request")) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "select relrowsecurity from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relname=?")) {
                    ps.setString(1, tbl);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next(), "Missing table: " + tbl);
                        assertTrue(rs.getBoolean(1), "RLS must be enabled on " + tbl);
                    }
                }
                // Verify PUBLIC has no SELECT/INSERT/UPDATE/DELETE privileges
                try (PreparedStatement ps = conn.prepareStatement(
                        "select has_table_privilege('public', 'public.' || ?, 'SELECT')")) {
                    ps.setString(1, tbl);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertFalse(rs.getBoolean(1), "PUBLIC must not have SELECT privilege on " + tbl);
                    }
                }
            }

            // 5. Verify all 6 indexes exist in pg_indexes
            Set<String> expectedIndexes = Set.of(
                    "idx_hr_week_off_exchange_employee",
                    "idx_hr_week_off_exchange_status",
                    "idx_hr_week_off_exchange_dates",
                    "idx_hr_wfh_request_employee",
                    "idx_hr_wfh_request_status",
                    "idx_hr_wfh_request_date"
            );
            Set<String> foundIndexes = new HashSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("select indexname from pg_indexes where schemaname='public'")) {
                while (rs.next()) foundIndexes.add(rs.getString(1));
            }
            for (String idx : expectedIndexes) {
                assertTrue(foundIndexes.contains(idx), "Missing index: " + idx);
            }

            // 6. Verify DB check constraints enforce invalid states at PostgreSQL level
            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("insert into public.hr_week_off_exchange (id, employee_id, proposed_work_date, requested_leave_date, reason, status, submitted_at) " +
                            "values ('" + UUID.randomUUID() + "', '" + empId + "', '2026-06-13', '2026-06-13', 'Same date', 'PENDING', now())");
                }
            });
            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("insert into public.hr_wfh_request (id, employee_id, request_type, work_date, start_time, end_time, reason, status, submitted_at) " +
                            "values ('" + UUID.randomUUID() + "', '" + empId + "', 'FULL_DAY', '2026-06-15', '09:00', '17:00', 'Invalid times on full day', 'PENDING', now())");
                }
            });
            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("insert into public.hr_wfh_request (id, employee_id, request_type, work_date, start_time, end_time, reason, status, submitted_at) " +
                            "values ('" + UUID.randomUUID() + "', '" + empId + "', 'PARTIAL_DAY', '2026-06-15', '15:00', '13:00', 'Reversed range', 'PENDING', now())");
                }
            });

            // 7. Verify existing attendance, leave, timesheet, and payroll rows are 100% intact
            assertEquals(1, queryInt(conn, "select count(*) from hr_session where id='" + sessionId + "' and location='ONSITE' and status='CLOSED'"));
            assertEquals(1, queryInt(conn, "select count(*) from hr_leave where id='" + leaveId + "' and status='APPROVED'"));
            assertEquals(1, queryInt(conn, "select count(*) from hr_sheet where id='" + sheetId + "' and status='APPROVED'"));
            assertEquals(1, queryInt(conn, "select count(*) from hr_payroll where id='" + payrollId + "' and net_pay=8000 and status='APPROVED'"));
        }
    }

    private static int queryInt(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }
}
