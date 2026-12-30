package com.bms.review.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskCheckTypeMigrationTest {
    @Test
    void requiresUniqueActiveCheckItemsAndPreservesExistingRows() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:task_check_sheet_upgrade;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        createOpinionFixture(jdbc);
        jdbc.execute("CREATE TABLE review_task (id BIGINT PRIMARY KEY, optional_workflow_version INT NOT NULL)");
        jdbc.update("INSERT INTO review_task VALUES (7, 2)");
        jdbc.execute("""
                CREATE TABLE task_check_item (
                    id BIGINT PRIMARY KEY, task_id BIGINT NOT NULL, item_id BIGINT NOT NULL,
                    check_scene VARCHAR(32) NOT NULL, checker_employee_no VARCHAR(64) NOT NULL,
                    branch_round INT NOT NULL, review_role VARCHAR(32), check_result VARCHAR(8),
                    delete_status TINYINT NOT NULL DEFAULT 0,
                    active_item_id BIGINT GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN item_id ELSE NULL END)
                )
                """);
        jdbc.execute("CREATE UNIQUE INDEX uk_task_check_item ON task_check_item(task_id, check_scene, checker_employee_no, branch_round, active_item_id)");
        jdbc.update("""
                INSERT INTO task_check_item (id, task_id, item_id, check_scene, checker_employee_no, branch_round, review_role, check_result)
                VALUES (1,7,10,'MAIN','',0,'PCB','PASS'),
                       (2,7,10,'STRUCTURE_SELF','E1',1,'STRUCTURE','PASS'),
                       (3,7,11,'STRUCTURE_SELF','E1',1,'STRUCTURE','NC'),
                       (4,7,10,'STRUCTURE_SELF','E1',2,'STRUCTURE','PASS'),
                       (5,7,10,'STRUCTURE_MUTUAL','E2',2,'STRUCTURE','FAIL'),
                       (6,7,20,'EXPERT_REVIEW','E3',0,'EMC','PASS'),
                       (7,7,30,'EXPERT_REVIEW','E3',0,NULL,'PASS')
                """);

        assertThatThrownBy(() -> migrate(source, "A", true))
                .isInstanceOf(ScriptStatementFailedException.class)
                .hasMessageContaining("ADD UNIQUE KEY uk_task_check_item_scene")
                .hasRootCauseInstanceOf(java.sql.SQLIntegrityConstraintViolationException.class);
        jdbc.update("UPDATE task_check_item SET delete_status=1 WHERE id=4");
        migrate(source, "A", true);

        assertThat(jdbc.queryForList("SELECT id FROM task_check_item ORDER BY id", Long.class))
                .containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L);
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(check_scene, ';', delete_status, ';', check_result) FROM task_check_item ORDER BY id
                """, String.class))
                .containsExactly("MAIN;0;PASS", "STRUCTURE_SELF;0;PASS", "STRUCTURE_SELF;0;NC", "STRUCTURE_SELF;1;PASS",
                        "STRUCTURE_MUTUAL;0;FAIL", "EXPERT_REVIEW;0;PASS", "EXPERT_REVIEW;0;PASS");
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_opinion WHERE id=2", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_opinion WHERE id=3", Integer.class)).isZero();
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns WHERE UPPER(table_name)='TASK_CHECK_ITEM'
                """, String.class)).contains("CHECK_SCENE").doesNotContain("CHECK_TYPE", "CHECKER_EMPLOYEE_NO", "BRANCH_ROUND", "REVIEW_ROLE");
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='REVIEW_TASK'", String.class))
                .doesNotContain("OPTIONAL_WORKFLOW_VERSION");
        assertThat(jdbc.queryForObject("SELECT id FROM review_task", Long.class)).isEqualTo(7L);
    }

    @Test
    void removesPreviouslyDeployedSheetTableAndRetainsHistory() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:remove_task_check_sheet;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        createOpinionFixture(jdbc);
        jdbc.execute("""
                CREATE TABLE task_check_sheet (
                    id BIGINT PRIMARY KEY, task_id BIGINT, check_scene VARCHAR(32), check_type VARCHAR(32),
                    round_no INT, owner_employee_no VARCHAR(64)
                )
                """);
        jdbc.execute("""
                CREATE TABLE task_check_item (
                    id BIGINT PRIMARY KEY, task_id BIGINT, item_id BIGINT, check_scene VARCHAR(32), check_sheet_id BIGINT,
                    check_result VARCHAR(8), delete_status INT DEFAULT 0,
                    active_item_id BIGINT GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN item_id ELSE NULL END)
                )
                """);
        jdbc.execute("CREATE UNIQUE INDEX uk_task_check_item_sheet ON task_check_item(task_id, check_scene, check_sheet_id, active_item_id)");
        jdbc.update("INSERT INTO task_check_sheet VALUES (10,7,'STRUCTURE_SELF','STRUCTURE_SELF',1,'E1'), (11,7,'STRUCTURE_SELF','STRUCTURE_SELF',2,'E2')");
        jdbc.update("""
                INSERT INTO task_check_item (id,task_id,item_id,check_scene,check_sheet_id,check_result)
                VALUES (1,7,100,'MAIN',0,'PASS'), (2,7,100,'STRUCTURE_SELF',10,'PASS'), (3,7,100,'STRUCTURE_SELF',11,'NC')
                """);

        jdbc.update("UPDATE task_check_item SET delete_status=1 WHERE id=3");
        migrate(source, "B", false);

        assertThat(jdbc.queryForList("SELECT CONCAT(id, ';', check_scene, ';', delete_status, ';', check_result) FROM task_check_item ORDER BY id", String.class))
                .containsExactly("1;MAIN;0;PASS", "2;STRUCTURE_SELF;0;PASS", "3;STRUCTURE_SELF;1;NC");
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema='PUBLIC'", String.class))
                .doesNotContain("TASK_CHECK_SHEET", "TASK_CHECK_SHEET_BACKFILL");
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='TASK_CHECK_ITEM'", String.class))
                .contains("CHECK_SCENE").doesNotContain("CHECK_TYPE", "CHECK_SHEET_ID");
    }

    private void createOpinionFixture(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE review_opinion (id BIGINT PRIMARY KEY, source_item_id BIGINT, is_draft INT, delete_status INT DEFAULT 0)");
        jdbc.update("INSERT INTO review_opinion (id, source_item_id, is_draft) VALUES (2,2,0), (3,3,1)");
    }

    private void migrate(DriverManagerDataSource source, String layout, boolean dropVersion) throws Exception {
        String script = new org.springframework.core.io.ClassPathResource("db/migrations/upgrade_task_checklist.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        String[] sections = script.split("(?m)^-- \\[[ABC]\\].*\\R");
        String sql = sections[0] + sections["A".equals(layout) ? 1 : 2] + (dropVersion ? sections[3] : "");
        // H2 中使用等效的索引语法。
        sql = sql.replace("ALTER TABLE task_check_item DROP INDEX ", "DROP INDEX ");
        var migration = new ResourceDatabasePopulator(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        migration.setSqlScriptEncoding("UTF-8");
        migration.execute(source);
    }
}
