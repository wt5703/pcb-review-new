package com.bms;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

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
        for (String table : List.of("review_file", "opinion_reply", "opinion_confirmation", "notification_send_record", "task_archive_snapshot")) {
            jdbc.execute("CREATE TABLE " + table + " (id BIGINT PRIMARY KEY)");
        }
        jdbc.execute("ALTER TABLE review_file ADD COLUMN task_id BIGINT");
        jdbc.execute("ALTER TABLE review_file ADD COLUMN uploaded_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP");
        jdbc.execute("ALTER TABLE review_file ADD COLUMN file_category VARCHAR(64)");
        jdbc.execute("ALTER TABLE review_file ADD COLUMN uploaded_by_employee_no VARCHAR(64)");
        jdbc.execute("CREATE TABLE review_task (id BIGINT PRIMARY KEY, assigned_reviewer_employee_nos VARCHAR(2000), review_roles VARCHAR(2000), reviewer_assignments VARCHAR(2000), designer_employee_no VARCHAR(64), review_description VARCHAR(2000))");
        jdbc.execute("CREATE TABLE review_opinion (id BIGINT PRIMARY KEY, task_id BIGINT NOT NULL, source_type VARCHAR(64) NOT NULL, raised_by_employee_no VARCHAR(64) NOT NULL, opinion_status VARCHAR(64) NOT NULL, is_draft BOOLEAN NOT NULL DEFAULT FALSE, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE task_flow_record (id BIGINT PRIMARY KEY, create_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE check_item_template (id BIGINT PRIMARY KEY, item_name VARCHAR(200) NOT NULL)");
        jdbc.execute("CREATE TABLE outbox_event (id BIGINT PRIMARY KEY, aggregate_type VARCHAR(64), aggregate_id BIGINT)");
        jdbc.execute("CREATE TABLE reviewer_whitelist (id BIGINT PRIMARY KEY, deleted BOOLEAN NOT NULL DEFAULT FALSE)");
        jdbc.execute("CREATE TABLE reviewer_whitelist_role (id BIGINT AUTO_INCREMENT PRIMARY KEY, deleted BOOLEAN NOT NULL DEFAULT FALSE, employee_no VARCHAR(64), review_role VARCHAR(64), created_by_employee_no VARCHAR(64), deleted_at TIMESTAMP, deleted_by_employee_no VARCHAR(64), UNIQUE KEY uk_roles(employee_no,review_role))");
        jdbc.execute("CREATE TABLE task_check_item (id BIGINT PRIMARY KEY, task_id BIGINT NOT NULL, item_id BIGINT NOT NULL, UNIQUE KEY uk_task_check_item(task_id,item_id))");
        jdbc.update("INSERT INTO review_task (id,assigned_reviewer_employee_nos) VALUES (1,'BMS001')");
        jdbc.update("INSERT INTO reviewer_whitelist VALUES (1,FALSE),(2,TRUE)");
        jdbc.update("INSERT INTO reviewer_whitelist_role (id,deleted) VALUES (1,FALSE),(2,TRUE)");
        jdbc.update("INSERT INTO task_check_item VALUES (1,1,10)");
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
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' AND column_name='delete_status'", Integer.class)).isEqualTo(15);
        assertThat(jdbc.queryForList("SELECT delete_status FROM reviewer_whitelist ORDER BY id", Integer.class)).containsExactly(0, 1);
        assertThat(jdbc.queryForList("SELECT delete_status FROM reviewer_whitelist_role ORDER BY id", Integer.class)).containsExactly(0, 1);
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='task_flow_record'", String.class))
                .contains("from_status", "to_status", "next_operator_employee_nos", "approval_role");
        jdbc.update("INSERT INTO review_task (assigned_reviewer_employee_nos) VALUES ('R')");
        assertThat(jdbc.queryForObject("SELECT MAX(id) FROM review_task", Long.class)).isGreaterThan(1L);
        jdbc.update("INSERT INTO check_item_template (id,item_name) VALUES (1,?)", "检查".repeat(500));
        assertThat(jdbc.queryForObject("SELECT LENGTH(item_name) FROM check_item_template WHERE id=1", Integer.class)).isEqualTo(1000);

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
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("docs/database/upgrade.sql"));
        String marker = "-- 2026-11-20：评审描述";
        assertThat(script).contains(marker);
        var migration = new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(
                script.substring(script.indexOf(marker), script.indexOf("-- 2026-11-21：")).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        migration.setSqlScriptEncoding("UTF-8");
        migration.execute(dataSource);
        assertThat(jdbc.queryForObject("SELECT review_description FROM review_task WHERE id=1", String.class)).isEqualTo("<p>历史描述</p>");
        String html = "<p>长篇评审描述</p>".repeat(6000);
        jdbc.update("UPDATE review_task SET review_description=?, ecn_review_type='PCB', change_reason='变更原因', process_cc_employee_nos='P1', structure_cc_employee_nos='S1' WHERE id=1", html);
        assertThat(jdbc.queryForObject("SELECT review_description FROM review_task WHERE id=1", String.class)).isEqualTo(html);
        assertThat(jdbc.queryForObject("SELECT change_reason FROM review_task WHERE id=1", String.class)).isEqualTo("变更原因");
    }

    @Test
    void renamesKnownRoleAndFileCodesWithoutChangingWhitelistOrDeleteStatus() throws Exception {
        migrate();
        jdbc.update("UPDATE review_task SET review_roles='PCB_EXPERT,STRUCTURE_EXPERT', reviewer_assignments='PCB_EXPERT:D;STRUCTURE_EXPERT:E', designer_employee_no='D' WHERE id=1");
        jdbc.update("INSERT INTO review_file (id,task_id,file_category,uploaded_by_employee_no,delete_status) VALUES (1,1,'PCB_STRUCTURE_REVIEW','D',0),(2,1,'PCB_STRUCTURE_REVIEW','E',1),(3,1,'PCB_REVIEW','D',0),(4,1,'SCHEMATIC_REVIEW','D',0)");
        jdbc.update("UPDATE review_opinion SET review_role='EMC_EXPERT' WHERE id=1");
        String sql = java.nio.file.Files.readString(java.nio.file.Path.of("docs/database/upgrade.sql"));
        var migration = new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(
                sql.substring(sql.indexOf("-- 2026-12-02：")).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        migration.execute(dataSource);
        assertThat(jdbc.queryForObject("SELECT review_roles FROM review_task WHERE id=1", String.class)).isEqualTo("PCB,STRUCTURE");
        assertThat(jdbc.queryForObject("SELECT reviewer_assignments FROM review_task WHERE id=1", String.class)).isEqualTo("PCB:D;STRUCTURE:E");
        assertThat(jdbc.queryForObject("SELECT review_role FROM review_opinion WHERE id=1", String.class)).isEqualTo("EMC");
        assertThat(jdbc.queryForList("SELECT file_category FROM review_file ORDER BY id", String.class))
                .containsExactly("STRUCTURE", "STRUCTURE_EXPERT", "PCB", "HARDWARE");
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_file WHERE id=2", Integer.class)).isEqualTo(1);
    }

    @Test
    void mergesLegacyMutualRolesWithoutDuplicatesAndDoesNotRestoreDeletedLegacyRoles() throws Exception {
        migrate();
        jdbc.update("INSERT INTO reviewer_whitelist_role (employee_no,review_role,created_by_employee_no,delete_status) VALUES ('A','PCB_MUTUAL_CHECK','ADMIN',0),('A','PCB_EXPERT','ADMIN',0),('B','SCHEMATIC_MUTUAL_CHECK','ADMIN',0),('B','HARDWARE_EXPERT','ADMIN',1),('C','PCB_MUTUAL_CHECK','ADMIN',1),('D','PCB_MUTUAL_CHECK','ADMIN',0)");
        String sql=java.nio.file.Files.readString(java.nio.file.Path.of("docs/database/upgrade.sql"));
        var migration=new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(
                sql.substring(sql.indexOf("-- 2026-12-02：互检候选人")).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        migration.execute(dataSource); migration.execute(dataSource);
        assertThat(jdbc.queryForList("SELECT employee_no FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role='PCB_EXPERT' ORDER BY employee_no",String.class)).containsExactly("A","D");
        assertThat(jdbc.queryForList("SELECT employee_no FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role='HARDWARE_EXPERT'",String.class)).containsExactly("B");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE employee_no='A' AND review_role='PCB_EXPERT'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK')",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviewer_whitelist_role WHERE employee_no='C' AND review_role='PCB_EXPERT'",Integer.class)).isZero();
    }

    private void migrate() {
        // H2 不支持 MySQL 的一条 ALTER 多个动作；仅在测试中拆分等价动作，不改生产 SQL 的合并写法。
        String sql;
        try { sql = java.nio.file.Files.readString(java.nio.file.Path.of("docs/database/upgrade.sql")); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        var pattern = java.util.regex.Pattern.compile("(?is)ALTER TABLE (\\w+)\\s+([^;]+);");
        sql = pattern.matcher(sql).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                "ALTER TABLE " + match.group(1) + " " + match.group(2).replaceAll(",\\s*(?=(?:ADD|DROP|MODIFY)\\s)", ";\nALTER TABLE " + match.group(1) + " ") + ";"));
        var migration = new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        migration.setSqlScriptEncoding("UTF-8");
        migration.execute(dataSource);
    }
}
