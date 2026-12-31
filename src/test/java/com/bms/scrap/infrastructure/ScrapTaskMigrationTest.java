package com.bms.scrap.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证旧报废单迁移后保留原 ID、历史日志，且流程外键真正切换到新主表。 */
class ScrapTaskMigrationTest {
    @Test
    void preservesLegacyDataAndSwitchesFlowForeignKeyToIndependentTasks() throws Exception {
        var source = legacyDatabase();
        var jdbc = new JdbcTemplate(source);
        insertLegacy(jdbc, 7, 0);
        insertLegacy(jdbc, 9, 1);
        jdbc.update("INSERT INTO review_task (id,review_type,task_name,delete_status) VALUES (50,'PCB','普通评审',0)");
        jdbc.update("INSERT INTO scrap_task_flow_record (task_id,action_code,operate_employee_no,from_status,to_status,next_operator_employee_nos) "
                + "VALUES (7,'APPROVE','PROCESS','PROCESS_REVIEWING','WAREHOUSE_PROCESSING','WAREHOUSE')");

        migrate(source);

        assertThat(jdbc.queryForList("SELECT id FROM scrap_task ORDER BY id", Long.class)).containsExactly(7L, 9L);
        assertThat(jdbc.queryForObject("SELECT delete_status FROM scrap_task WHERE id=7", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT delete_status FROM scrap_task WHERE id=9", Integer.class)).isEqualTo(1);
        var row = jdbc.queryForMap("SELECT * FROM scrap_task WHERE id=7");
        assertThat(row).containsEntry("pcb_name", "报废PCB").containsEntry("board_position", "A-11")
                .containsEntry("scrap_reason", "<p>损坏</p>").containsEntry("inventory_quantity", 3)
                .containsEntry("storage_location", "W01").containsEntry("project_no", "PRJ-7")
                .containsEntry("project_name", "电池项目").containsEntry("substrate_version", "V2")
                .containsEntry("substrate_supplier", "供应商").containsEntry("processing_method_code", "METHOD")
                .containsEntry("pcb_type", "BMU").containsEntry("task_status", "WAREHOUSE_PROCESSING")
                .containsEntry("warehouse_result", "ISOLATED").containsEntry("creator_employee_no", "PLAN")
                .containsEntry("creator_name", "计划员").containsEntry("assigned_employee_nos", "WAREHOUSE")
                .containsEntry("version", 4L);
        assertThat(row.get("created_at").toString()).isEqualTo("2026-11-01 10:00:00.0");
        assertThat(row.get("updated_at").toString()).isEqualTo("2026-11-02 11:00:00.0");
        assertThat(row.get("status_code")).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_task WHERE review_type='PCB_SCRAP' AND delete_status=0", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_task WHERE id=50", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT to_status FROM scrap_task_flow_record WHERE task_id=7", String.class)).isEqualTo("WAREHOUSE_PROCESSING");

        // 只有 review_task 中存在的 ID，不能再被当作报废单挂接流程日志。
        assertThatThrownBy(() -> jdbc.update("INSERT INTO scrap_task_flow_record (task_id,action_code,operate_employee_no,to_status,next_operator_employee_nos) "
                + "VALUES (50,'CREATE','PLAN','RND_REVIEWING','RND')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void stopsOnConflictingIdsWithoutHidingUnmigratedLegacyTasks() throws Exception {
        var source = legacyDatabase();
        var jdbc = new JdbcTemplate(source);
        insertLegacy(jdbc, 7, 0);
        migrate(source);
        // 模拟迁移前已存在同 ID 报废单；重跑不得静默忽略冲突并隐藏旧记录。
        jdbc.update("UPDATE review_task SET delete_status=0 WHERE id=7");

        assertThatThrownBy(() -> migrate(source)).isInstanceOf(ScriptStatementFailedException.class);

        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_task WHERE id=7", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scrap_task", Integer.class)).isEqualTo(1);
    }

    @Test
    void upgradesOptionalProjectNameAndPlacesDictionaryStatusAfterSubstrateVersion() throws Exception {
        var source = legacyDatabase();
        var jdbc = new JdbcTemplate(source);
        insertLegacy(jdbc, 7, 0);
        migrate(source);
        // 模拟已经部署的旧 scrap_task：项目名称必填，且没有独立字典状态列。
        jdbc.execute("ALTER TABLE scrap_task DROP COLUMN status_code");
        jdbc.execute("ALTER TABLE scrap_task MODIFY COLUMN project_name VARCHAR(200) NOT NULL");
        String sql = new FileSystemResource("docs/database/upgrade_scrap_form_status.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        // H2 不支持 MySQL 一条 ALTER 中的多个动作，仅拆分为等效 ALTER。
        execute(source, sql.replace(",\n    ADD COLUMN", ";\nALTER TABLE scrap_task ADD COLUMN"));

        var columns = jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='scrap_task' ORDER BY ordinal_position", String.class);
        assertThat(columns.indexOf("status_code")).isEqualTo(columns.indexOf("substrate_version") + 1);
        assertThat(jdbc.queryForObject("SELECT status_code FROM scrap_task WHERE id=7", String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT task_status FROM scrap_task WHERE id=7", String.class)).isEqualTo("WAREHOUSE_PROCESSING");
        assertThat(jdbc.queryForObject("SELECT warehouse_result FROM scrap_task WHERE id=7", String.class)).isEqualTo("ISOLATED");
        jdbc.update("UPDATE scrap_task SET project_name=NULL, status_code='DICT_VALUE' WHERE id=7");
        assertThat(jdbc.queryForObject("SELECT project_name FROM scrap_task WHERE id=7", String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT status_code FROM scrap_task WHERE id=7", String.class)).isEqualTo("DICT_VALUE");
    }

    private DriverManagerDataSource legacyDatabase() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:scrap_migration_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE review_task (
                    id BIGINT PRIMARY KEY, delete_status TINYINT DEFAULT 0, review_type VARCHAR(32), task_name VARCHAR(200),
                    scrap_board_position VARCHAR(128), scrap_reason TEXT, scrap_inventory_quantity INT,
                    scrap_storage_location VARCHAR(128), project_no VARCHAR(100), project_name VARCHAR(200),
                    scrap_substrate_version VARCHAR(128), scrap_substrate_supplier VARCHAR(200), scrap_processing_method VARCHAR(64),
                    pcb_type VARCHAR(64), task_status VARCHAR(64), scrap_warehouse_result VARCHAR(32),
                    designer_employee_no VARCHAR(64), designer_name VARCHAR(100), assigned_reviewer_employee_nos TEXT,
                    version BIGINT, created_at TIMESTAMP, updated_at TIMESTAMP
                )
                """);
        // 模拟旧模块的流程日志外键；其余定义使用当前安装脚本，避免重复维护字段。
        String setup = new FileSystemResource("docs/database/upgrade_pcb_scrap.sql").getContentAsString(StandardCharsets.UTF_8);
        execute(source, setup.replace("REFERENCES scrap_task(id)", "REFERENCES review_task(id)"));
        return source;
    }

    private void insertLegacy(JdbcTemplate jdbc, long id, int deleted) {
        jdbc.update("""
                INSERT INTO review_task VALUES (?,?,'PCB_SCRAP','报废PCB','A-11','<p>损坏</p>',3,'W01','PRJ-7','电池项目',
                    'V2','供应商','METHOD','BMU','WAREHOUSE_PROCESSING','ISOLATED','PLAN','计划员','WAREHOUSE',4,
                    TIMESTAMP '2026-11-01 10:00:00', TIMESTAMP '2026-11-02 11:00:00')
                """, id, deleted);
    }

    private void migrate(DriverManagerDataSource source) throws Exception {
        String sql = new FileSystemResource("docs/database/migrate_scrap_tasks_from_review_task.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        // 仅将 MySQL 的复合 ALTER 与事务语法转换为 H2 等效语法，业务 SQL 使用同一份生产脚本。
        sql = sql.replace("START TRANSACTION;", "BEGIN;").replaceAll(
                "ALTER TABLE (scrap_task_\\w+)\\s+DROP FOREIGN KEY (\\w+),\\s+ADD CONSTRAINT",
                "ALTER TABLE $1 DROP CONSTRAINT $2; ALTER TABLE $1 ADD CONSTRAINT");
        execute(source, sql);
    }

    private void execute(DriverManagerDataSource source, String sql) {
        var scripts = new ResourceDatabasePopulator(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        scripts.setSqlScriptEncoding("UTF-8");
        scripts.execute(source);
    }
}
