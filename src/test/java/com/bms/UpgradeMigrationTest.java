package com.bms;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 从未执行本次升级的旧表结构运行唯一增量脚本，验证最终结构、历史回填及有效记录唯一约束。 */
class UpgradeMigrationTest {
    private DriverManagerDataSource dataSource;
    private Connection connection;
    private JdbcTemplate jdbc;

    @BeforeEach
    void createLegacySchema() throws SQLException {
        dataSource = new DriverManagerDataSource("jdbc:h2:mem:upgrade_migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE", "sa", "");
        connection = dataSource.getConnection();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE review_file (id BIGINT PRIMARY KEY, task_id BIGINT, uploaded_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "file_category VARCHAR(64), uploaded_by_employee_no VARCHAR(64), delete_status TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE review_task (id BIGINT PRIMARY KEY, review_roles VARCHAR(2000), reviewer_assignments VARCHAR(2000), designer_employee_no VARCHAR(64), review_description VARCHAR(2000))");
        jdbc.execute("CREATE TABLE review_opinion (id BIGINT PRIMARY KEY, task_id BIGINT NOT NULL, source_type VARCHAR(64) NOT NULL, raised_by_employee_no VARCHAR(64) NOT NULL, opinion_status VARCHAR(64) NOT NULL, is_draft BOOLEAN NOT NULL DEFAULT FALSE, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE task_flow_record (id BIGINT PRIMARY KEY, create_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE reviewer_whitelist_role (id BIGINT AUTO_INCREMENT PRIMARY KEY, employee_no VARCHAR(64) NOT NULL, "
                + "review_role VARCHAR(64) NOT NULL, created_by_employee_no VARCHAR(64) NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "delete_status TINYINT DEFAULT 0, deleted_at TIMESTAMP, deleted_by_employee_no VARCHAR(64), UNIQUE KEY uk_roles(employee_no,review_role))");
        jdbc.execute("CREATE TABLE task_check_item (id BIGINT PRIMARY KEY, task_id BIGINT NOT NULL, item_id BIGINT NOT NULL, "
                + "delete_status TINYINT DEFAULT 0, active_item_id BIGINT GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN item_id ELSE NULL END))");
        jdbc.execute("CREATE UNIQUE INDEX uk_task_check_item ON task_check_item(task_id,active_item_id)");
        jdbc.execute("CREATE TABLE review_submission (id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT NOT NULL, source_type VARCHAR(64) NOT NULL, "
                + "reviewer_employee_no VARCHAR(64) NOT NULL, delete_status TINYINT DEFAULT 0, "
                + "active_source_type VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN source_type ELSE NULL END))");
        jdbc.execute("CREATE UNIQUE INDEX uk_review_submission_active ON review_submission(task_id,active_source_type,reviewer_employee_no)");
        jdbc.update("INSERT INTO review_task (id) VALUES (1)");
        jdbc.update("INSERT INTO task_check_item (id,task_id,item_id) VALUES (1,1,10)");
        for (int i = 1; i <= 5; i++) {
            jdbc.update("INSERT INTO review_opinion (id,task_id,source_type,raised_by_employee_no,opinion_status,is_draft) VALUES (?,1,?,?,'CONFIRMED_PASS',?)",
                    i, i == 4 ? "MUTUAL_EXTRA" : "PCB_REVIEW", "BMS00" + i, i == 5);
        }
        jdbc.update("INSERT INTO review_opinion (id,task_id,source_type,raised_by_employee_no,opinion_status) VALUES (6,1,'PCB_REVIEW','BMS003','PENDING_REPLY')");
        jdbc.update("INSERT INTO review_opinion (id,task_id,source_type,raised_by_employee_no,opinion_status) VALUES (7,1,'MUTUAL_CHECK_ITEM','BMS004','CONFIRMED_PASS')");
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @Test
    void upgradesAllTablesAndAllowsNewRowsAfterLogicalDeletion() {
        migrate();
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='review_opinion'", String.class)).doesNotContain("review_stage");
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='review_submission'", String.class)).contains("review_stage");
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='pcb_review_branch'", String.class))
                .contains("branch_type", "branch_status", "round_no", "delete_status");

        jdbc.update("INSERT INTO review_submission(task_id,review_stage,review_role,reviewer_employee_no) VALUES (1,'PCB_EXPERT_REVIEWING','PCB_EXPERT','BMS002')");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO review_submission(task_id,review_stage,review_role,reviewer_employee_no) VALUES (1,'PCB_EXPERT_REVIEWING','PCB_EXPERT','BMS002')"))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        jdbc.update("UPDATE review_submission SET delete_status=1 WHERE task_id=1");
        jdbc.update("INSERT INTO review_submission(task_id,review_stage,review_role,reviewer_employee_no) VALUES (1,'PCB_EXPERT_REVIEWING','PCB_EXPERT','BMS002')");
        jdbc.update("UPDATE task_check_item SET delete_status=1 WHERE id=1");
        jdbc.update("INSERT INTO task_check_item(id,task_id,item_id) VALUES (2,1,10)");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_submission WHERE task_id=1 AND reviewer_employee_no='BMS002'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_check_item WHERE task_id=1", Integer.class)).isEqualTo(2);
    }

    @Test
    void doesNotInferExplicitReviewCompletionFromClosedOpinions() {
        migrate();
        assertThat(jdbc.queryForList("SELECT CONCAT(review_stage, ':', review_role, ':', reviewer_employee_no) FROM review_submission ORDER BY reviewer_employee_no", String.class))
                .isEmpty(); // 意见通过不等于点击评审完成，当前升级脚本不自动补齐完成记录。
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_opinion WHERE review_role IS NOT NULL OR opinion_type IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT optional_workflow_version FROM review_task WHERE id=1", Integer.class)).isEqualTo(1);
        jdbc.update("INSERT INTO task_check_item(id,task_id,item_id,check_scene,checker_employee_no,branch_round) VALUES(2,1,10,'STRUCTURE_SELF','E1',1)");
        jdbc.update("INSERT INTO task_check_item(id,task_id,item_id,check_scene,checker_employee_no,branch_round) VALUES(3,1,10,'STRUCTURE_MUTUAL','E2',1)");
        jdbc.update("INSERT INTO task_check_item(id,task_id,item_id,check_scene,checker_employee_no,branch_round) VALUES(4,1,10,'STRUCTURE_SELF','E1',2)");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_check_item", Integer.class)).isEqualTo(4);
    }

    @Test
    void expandsDescriptionAndAddsEcnAndCopyFieldsOnAnAlreadyUpgradedDatabase() throws Exception {
        jdbc.update("UPDATE review_task SET review_description='<p>历史描述</p>' WHERE id=1");
        // 已执行旧升级的库仅运行本次追加部分，与部署说明保持一致。
        migrate();
        assertThat(jdbc.queryForObject("SELECT review_description FROM review_task WHERE id=1", String.class)).isEqualTo("<p>历史描述</p>");
        String html = "<p>长篇评审描述</p>".repeat(6000);
        jdbc.update("UPDATE review_task SET review_description=?, ecn_review_type='PCB', change_reason='变更原因', cc_employee_nos='P1,S1' WHERE id=1", html);
        assertThat(jdbc.queryForObject("SELECT review_description FROM review_task WHERE id=1", String.class)).isEqualTo(html);
        assertThat(jdbc.queryForObject("SELECT change_reason FROM review_task WHERE id=1", String.class)).isEqualTo("变更原因");
    }

    @Test
    void renamesKnownRoleAndFileCodesWithoutChangingWhitelistOrDeleteStatus() throws Exception {
        migrate();
        jdbc.update("UPDATE review_task SET review_roles='PCB_EXPERT,STRUCTURE_EXPERT', reviewer_assignments='PCB_EXPERT:D;STRUCTURE_EXPERT:E', designer_employee_no='D' WHERE id=1");
        jdbc.update("INSERT INTO review_file (id,task_id,file_category,uploaded_by_employee_no,delete_status) VALUES (1,1,'PCB_STRUCTURE_REVIEW','D',0),(2,1,'PCB_STRUCTURE_REVIEW','E',1),(3,1,'PCB_REVIEW','D',0),(4,1,'SCHEMATIC_REVIEW','D',0)");
        jdbc.update("UPDATE review_opinion SET review_role='EMC_EXPERT' WHERE id=1");
        String sql = migrationSql();
        executeSql(sql.substring(sql.indexOf("-- 2026-12-02：统一评审角色"), sql.indexOf("-- 流程重入后的文件")));
        assertThat(jdbc.queryForObject("SELECT review_roles FROM review_task WHERE id=1", String.class)).isEqualTo("PCB,STRUCTURE");
        assertThat(jdbc.queryForObject("SELECT reviewer_assignments FROM review_task WHERE id=1", String.class)).isEqualTo("PCB:D;STRUCTURE:E");
        assertThat(jdbc.queryForObject("SELECT review_role FROM review_opinion WHERE id=1", String.class)).isEqualTo("EMC");
        assertThat(jdbc.queryForList("SELECT file_category FROM review_file ORDER BY id", String.class))
                .containsExactly("STRUCTURE", "STRUCTURE_EXPERT", "PCB", "HARDWARE");
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_file WHERE id=2", Integer.class)).isEqualTo(1);
    }

    @Test
    void mergesLegacyMutualRolesWithoutDuplicatesAndDoesNotRestoreDeletedLegacyRoles() throws Exception {
        jdbc.update("INSERT INTO reviewer_whitelist_role (employee_no,review_role,created_by_employee_no,delete_status) VALUES ('A','PCB_MUTUAL_CHECK','ADMIN',0),('A','PCB_EXPERT','ADMIN',0),('B','SCHEMATIC_MUTUAL_CHECK','ADMIN',0),('B','HARDWARE_EXPERT','ADMIN',1),('C','PCB_MUTUAL_CHECK','ADMIN',1),('D','PCB_MUTUAL_CHECK','ADMIN',0)");
        String sql = migrationSql();
        String mutualMigration = sql.substring(sql.indexOf("-- 2026-12-02：互检候选人"), sql.indexOf("-- 2026-12-07：将有效白名单角色"));
        executeSql(mutualMigration);
        executeSql(mutualMigration);
        assertThat(jdbc.queryForList("SELECT employee_no FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role='PCB_EXPERT' ORDER BY employee_no",String.class)).containsExactly("A","D");
        assertThat(jdbc.queryForList("SELECT employee_no FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role='HARDWARE_EXPERT'",String.class)).containsExactly("B");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE employee_no='A' AND review_role='PCB_EXPERT'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK')",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE employee_no='C' AND review_role='PCB_EXPERT'",Integer.class)).isZero();
    }

    @Test
    void migratesActiveWhitelistRolesToReviewRoleCodesWithoutDuplicates() throws Exception {
        jdbc.update("""
                INSERT INTO reviewer_whitelist_role (employee_no, review_role, created_by_employee_no, delete_status) VALUES
                ('A','HARDWARE_EXPERT','ADMIN',0), ('A','HARDWARE','ADMIN',0),
                ('B','EMC_EXPERT','ADMIN',0), ('B','EMC','ADMIN',1),
                ('C','PCB_EXPERT','ADMIN',1), ('D','PCB_EXPERT','ADMIN',0),
                ('E','PROCESS_EXPERT','ADMIN',0), ('F','STRUCTURE_EXPERT','ADMIN',0)
                """);
        String sql = migrationSql();
        String whitelistSql = sql.substring(sql.indexOf("-- 2026-12-07：将有效白名单角色"));
        executeSql(whitelistSql);
        executeSql(whitelistSql);

        assertThat(jdbc.queryForList("SELECT CONCAT(employee_no, ':', review_role) FROM reviewer_whitelist_role "
                + "WHERE employee_no IS NOT NULL AND delete_status=0 ORDER BY employee_no", String.class))
                .containsExactly("A:HARDWARE", "B:EMC", "D:PCB", "E:PROCESS", "F:STRUCTURE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE employee_no='C' AND review_role='PCB'", Integer.class)).isZero();
    }

    private void migrate() {
        executeSql(migrationSql());
    }

    private String migrationSql() {
        try { return new org.springframework.core.io.ClassPathResource("db/migrations/upgrade_after_2026-11-20.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private void executeSql(String sql) {
        // H2 不支持 MySQL 的一条 ALTER 多个动作；仅在测试中拆分等价动作，不改生产 SQL 的合并写法。
        var pattern = java.util.regex.Pattern.compile("(?is)ALTER TABLE (\\w+)\\s+((?:'[^']*'|[^;'])+);");
        sql = pattern.matcher(sql).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                "ALTER TABLE " + match.group(1) + " " + match.group(2).replaceAll(",\\s*(?=(?:ADD|DROP|MODIFY)\\s)", ";\nALTER TABLE " + match.group(1) + " ") + ";"));
        sql = sql.replaceAll("(?i)ALTER TABLE \\w+ DROP INDEX (\\w+)", "DROP INDEX $1")
                .replaceAll("(?i)ALTER TABLE (\\w+) ADD (UNIQUE )?(?:KEY|INDEX) (\\w+)\\s*(\\([^;]+\\))", "CREATE $2INDEX $3 ON $1$4")
                .replace("START TRANSACTION;", "BEGIN;");
        var migration = new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        migration.setSqlScriptEncoding("UTF-8");
        migration.execute(dataSource);
    }
}
