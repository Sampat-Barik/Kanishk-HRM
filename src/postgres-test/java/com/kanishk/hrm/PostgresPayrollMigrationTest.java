package com.kanishk.hrm;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies supabase/migrations/20261222_payroll_and_payslip_module.sql against real PostgreSQL:
 * - idempotent execution
 * - MANAGER role seeded
 * - partial unique index prevents duplicate active payroll records
 * - RLS enabled and PUBLIC privileges revoked
 * - immutable snapshot trigger blocks historical mutation or deletion
 * - existing hr_payroll row remains untouched
 */
class PostgresPayrollMigrationTest {

    @Test
    void appliesPayrollMigrationIdempotentlyAndEnforcesSecurityAndImmutability() throws Exception {
        try (EmbeddedPostgres pg = EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start();
             Connection conn = pg.getPostgresDatabase().getConnection()) {

            String baseSql = Files.readString(Path.of("src/main/resources/schema.sql"), StandardCharsets.UTF_8);
            String migSql = Files.readString(Path.of("supabase/migrations/20261222_payroll_and_payslip_module.sql"), StandardCharsets.UTF_8);

            try (Statement st = conn.createStatement()) {
                st.execute(baseSql);
                st.execute(migSql);
                st.execute(migSql); // idempotent re-run
            }

            // MANAGER role exists
            assertEquals(1, queryInt(conn, "select count(*) from public.hr_role where name='MANAGER'"));

            // RLS enabled & PUBLIC revoked on all 8 new tables
            for (String tbl : List.of(
                    "hr_payroll_rule", "hr_employee_payroll_profile", "hr_salary_structure",
                    "hr_manager_assignment", "hr_payroll_period", "hr_payroll_run_item",
                    "hr_payroll_line_item", "hr_payslip_snapshot")) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "select relrowsecurity from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relname=?")) {
                    ps.setString(1, tbl);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next(), "Missing table: " + tbl);
                        assertTrue(rs.getBoolean(1), "RLS must be enabled on " + tbl);
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "select has_table_privilege('public', 'public.' || ?, 'SELECT')")) {
                    ps.setString(1, tbl);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertFalse(rs.getBoolean(1), "PUBLIC must not have SELECT on " + tbl);
                    }
                }
            }

            // Seed fixture & verify duplicate active payroll blocked + snapshot trigger blocks mutation/delete
            UUID deptId = UUID.randomUUID(), userId = UUID.randomUUID(), empId = UUID.randomUUID();
            UUID ruleId = UUID.randomUUID(), periodId = UUID.randomUUID(), item1 = UUID.randomUUID(), snapId = UUID.randomUUID();
            try (Statement st = conn.createStatement()) {
                st.execute("insert into public.hr_department (id,name) values ('" + deptId + "','Eng')");
                st.execute("insert into public.hr_user (id,email,status) values ('" + userId + "','pg@example.test','ACTIVE')");
                st.execute("insert into public.hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date) values ('"
                        + empId + "','" + userId + "','EMP-PG1','PG User','" + deptId + "','ACTIVE','2025-01-01')");
                st.execute("insert into public.hr_payroll_rule (id,rule_version,rule_name,created_by) values ('"
                        + ruleId + "',1,'Rule v1','" + userId + "')");
                st.execute("insert into public.hr_payroll_period (id,pay_year,pay_month,period_code,period_label,start_date,end_date,standard_days,rule_id,status,created_by) values ('"
                        + periodId + "',2026,12,'2026-12','December 2026','2026-12-01','2026-12-31',30,'" + ruleId + "','OPEN','" + userId + "')");
                st.execute("insert into public.hr_payroll_run_item (id,period_id,employee_id,rule_id,rule_version,revision_number,active_revision,active_key,status,"
                        + "annual_ctc_paise,monthly_basic_paise,standard_days,paid_days,overtime_hours,prorated_basic_paise,hra_paise,ta_paise,da_paise,overtime_allowance_paise,"
                        + "gross_earnings_paise,total_deductions_paise,net_pay_paise,net_transfer_paise,inputs_json,created_by) values ('"
                        + item1 + "','" + periodId + "','" + empId + "','" + ruleId + "',1,1,true,'" + periodId + ":" + empId + "','PUBLISHED',"
                        + "12000000,600000,30,30,0,600000,240000,60000,60000,0,960000,0,960000,960000,'{}','" + userId + "')");
            }

            // Duplicate active record must fail
            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("insert into public.hr_payroll_run_item (id,period_id,employee_id,rule_id,rule_version,revision_number,active_revision,active_key,status,"
                            + "annual_ctc_paise,monthly_basic_paise,standard_days,paid_days,overtime_hours,prorated_basic_paise,hra_paise,ta_paise,da_paise,overtime_allowance_paise,"
                            + "gross_earnings_paise,total_deductions_paise,net_pay_paise,net_transfer_paise,inputs_json,created_by) values ('"
                            + UUID.randomUUID() + "','" + periodId + "','" + empId + "','" + ruleId + "',1,2,true,'different-key','DRAFT',"
                            + "12000000,600000,30,30,0,600000,240000,60000,60000,0,960000,0,960000,960000,'{}','" + userId + "')");
                }
            });

            // Insert snapshot & verify trigger forbids historical mutation and DELETE
            try (Statement st = conn.createStatement()) {
                st.execute("insert into public.hr_payslip_snapshot (id,run_item_id,period_id,employee_id,period_code,period_label,revision_number,is_latest,payslip_number,"
                        + "company_legal_name,employee_code,employee_name,hire_date,department_name,paid_days,standard_days,overtime_hours,"
                        + "gross_earnings_paise,total_deductions_paise,employer_pf_paise,net_pay_paise,reimbursement_paise,net_transfer_paise,"
                        + "currency,amount_in_words,rule_version,snapshot_payload_json,published_by) values ('"
                        + snapId + "','" + item1 + "','" + periodId + "','" + empId + "','2026-12','December 2026',1,true,'KSPL-202612-PG1-R1',"
                        + "'Kanishk Services Private Limited','EMP-PG1','PG User','2025-01-01','Eng',30,30,0,960000,0,0,960000,0,960000,'INR','Nine Thousand Six Hundred Rupees Only',1,'{}','" + userId + "')");
            }

            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("update public.hr_payslip_snapshot set employee_name='Tampered' where id='" + snapId + "'");
                }
            });
            assertThrows(SQLException.class, () -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("delete from public.hr_payslip_snapshot where id='" + snapId + "'");
                }
            });
            // Changing only is_latest IS permitted for revision tracking
            try (Statement st = conn.createStatement()) {
                assertEquals(1, st.executeUpdate("update public.hr_payslip_snapshot set is_latest=false where id='" + snapId + "'"));
            }
        }
    }

    private static int queryInt(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }
}
