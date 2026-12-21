package com.kanishk.hrm;

import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Component
public class Store {
    public final JdbcTemplate db;
    public Store(JdbcTemplate db) { this.db = db; }

    public List<Map<String,Object>> rows(String sql, Object... args) {
        return db.query(sql, (rs, index) -> {
            Map<String,Object> row = new LinkedHashMap<>();
            for (int i=1; i<=rs.getMetaData().getColumnCount(); i++) {
                String[] parts = rs.getMetaData().getColumnLabel(i).toLowerCase(Locale.ROOT).split("_");
                String key = parts[0];
                for (int j=1; j<parts.length; j++) key += Character.toUpperCase(parts[j].charAt(0)) + parts[j].substring(1);
                Object value = rs.getObject(i);
                if (rs.getMetaData().getColumnType(i)==Types.TIMESTAMP_WITH_TIMEZONE
                        || "timestamptz".equalsIgnoreCase(rs.getMetaData().getColumnTypeName(i))) {
                    value = rs.getObject(i, OffsetDateTime.class);
                }
                row.put(key, value);
            }
            return row;
        }, args);
    }
    public Map<String,Object> one(String sql, Object... args) {
        return rows(sql,args).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Record not found"));
    }
    public UUID user() { return UUID.fromString(SecurityContextHolder.getContext().getAuthentication().getName()); }
    public boolean isAdmin() {
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
    }
    public boolean isHr() {
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_HR"));
    }
    public boolean isManager() {
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER"));
    }
    public boolean isHrOrAdmin() { return isAdmin() || isHr(); }
    public String role() {
        if (isAdmin()) return "ADMIN";
        if (isHr()) return "HR";
        if (isManager()) return "MANAGER";
        return "EMPLOYEE";
    }
    public Map<String, Boolean> permissions() {
        boolean fullAdmin = isAdmin();
        boolean hrCapable = isHrOrAdmin();
        boolean mgrCapable = isManager() || hrCapable;
        Map<String, Boolean> perms = new LinkedHashMap<>();
        perms.put("manageEmployees", hrCapable);
        perms.put("manageHrAccounts", fullAdmin);
        perms.put("manageRoles", fullAdmin);
        perms.put("manageDepartments", fullAdmin);
        perms.put("manageAttendance", hrCapable);
        perms.put("manageLeave", hrCapable);
        perms.put("viewPayroll", hrCapable);
        perms.put("managePayroll", fullAdmin);
        perms.put("managePayrollRuns", hrCapable);
        perms.put("reviewTeamPayroll", mgrCapable);
        perms.put("viewOwnPayslips", true);
        perms.put("manageSystemSettings", fullAdmin);
        perms.put("viewAuditLogs", fullAdmin);
        perms.put("manageTraining", hrCapable);
        perms.put("manageMeetings", hrCapable);
        perms.put("manageRecruitment", hrCapable);
        return perms;
    }
    public UUID employee() { return (UUID)one("select id from hr_employee where user_id=?",user()).get("id"); }
    public void lockEmployee() { one("select id from hr_employee where user_id=? for update",user()); }
    public void owner(Object id) { if (!employee().equals(id)) throw new ResponseStatusException(HttpStatus.FORBIDDEN); }
    public Map<String,Object> insert(String table, String columns, Object... values) {
        UUID id = UUID.randomUUID();
        List<Object> args = new ArrayList<>(); args.add(id); Collections.addAll(args,values);
        db.update("insert into hr_"+table+" (id,"+columns+") values ("+String.join(",",Collections.nCopies(args.size(),"?"))+")",args.toArray());
        return one("select * from hr_"+table+" where id=?",id);
    }
    public List<Map<String,Object>> scoped(String table) {
        String sql="select * from hr_"+table;
        return isHrOrAdmin()?rows(sql):rows(sql+" where employee_id=?",employee());
    }
    public Map<String,Object> transition(String table, UUID id, String before, String after, boolean log) {
        one("select id from hr_"+table+" where id=? for update",id);
        int changed=db.update("update hr_"+table+" set status=? where id=? and status=?",after,id,before);
        if (changed!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Invalid current status");
        if (log) insert("approval","entity_type,entity_id,status,reviewer_id,actioned_at",table,id,after,user(),OffsetDateTime.now());
        audit(table,id,after);
        return one("select * from hr_"+table+" where id=?",id);
    }
    public void audit(String entity, UUID id, String action) {
        db.update("insert into hr_audit (id,actor_id,entity_type,entity_id,action,created_at) values (?,?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(),user(),entity,id,action);
    }
}
@RestControllerAdvice
class Errors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String,String>> status(ResponseStatusException ex){
        String message=ex.getReason()!=null?ex.getReason():ex.getStatus().getReasonPhrase();
        return ResponseEntity.status(ex.getStatus()).body(Map.of("message",message));
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String,String> conflict(){return Map.of("message","Duplicate, missing reference or invalid field length");}
    @ExceptionHandler({IllegalArgumentException.class,java.time.DateTimeException.class,ArithmeticException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> invalid(RuntimeException ex){return Map.of("message","Invalid request field or value");}
}
