package com.bms.scrap.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证历史附件迁入共享文件表时避开主键冲突，并保留下载标识与历史数据。 */
class ScrapAttachmentMigrationTest {
    @Test
    void migratesAllMetadataWithNewPrimaryKeysAndRemovesTheOldTable() throws Exception {
        var source = database();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO scrap_task_attachment (id,task_id,file_category,file_id,file_name,file_size,resource_path,uploaded_by_employee_no,uploaded_at,delete_status) "
                + "VALUES (1,7,'OA_SCRAP_PROCESS','legacy-oa','流程.PDF',12,'/old/oa','WAREHOUSE',TIMESTAMP '2026-11-01 12:00:00',0),"
                + "(2,7,'MATERIAL_RETURN_SLIP','legacy-slip','退料单.pdf',13,'/old/slip','WAREHOUSE',TIMESTAMP '2026-11-02 12:00:00',1),"
                + "(3,7,'MATERIAL_RETURN_SLIP','legacy-readme','README',14,'/old/readme','WAREHOUSE',TIMESTAMP '2026-11-03 12:00:00',0)");

        migrate(source);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_file", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT id FROM review_file ORDER BY id", Long.class)).containsExactly(100L, 101L, 102L, 103L);
        assertThat(jdbc.queryForObject("SELECT file_id FROM review_file WHERE id=100", String.class)).isEqualTo("review-uuid");
        var oa = jdbc.queryForMap("SELECT * FROM review_file WHERE file_id='legacy-oa'");
        assertThat(oa).containsEntry("task_id", 7L).containsEntry("file_category", "OA_SCRAP_PROCESS")
                .containsEntry("file_name", "流程.PDF").containsEntry("file_size", 12L).containsEntry("file_format", "pdf")
                .containsEntry("resource_path", "/old/oa").containsEntry("uploaded_by_employee_no", "WAREHOUSE")
                .containsEntry("uploaded_stage", "WAREHOUSE_PROCESSING").containsEntry("is_latest", true).containsEntry("md5", "");
        assertThat(oa.get("uploaded_at").toString()).isEqualTo("2026-11-01 12:00:00.0");
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_file WHERE file_id='legacy-slip'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT is_latest FROM review_file WHERE file_id='legacy-slip'", Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT file_format FROM review_file WHERE file_id='legacy-readme'", String.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_name='scrap_task_attachment'", Integer.class)).isZero();
    }

    @Test
    void keepsOriginalFilesAndOldTableWhenUuidConflicts() throws Exception {
        var source = database();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO scrap_task_attachment (task_id,file_category,file_id,file_name,file_size,resource_path,uploaded_by_employee_no) "
                + "VALUES (7,'OA_SCRAP_PROCESS','review-uuid','冲突.pdf',12,'/conflict','WAREHOUSE')");

        assertThatThrownBy(() -> migrate(source)).isInstanceOf(ScriptStatementFailedException.class);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scrap_task_attachment", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_file", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT file_category FROM review_file WHERE file_id='review-uuid'", String.class)).isEqualTo("PCB");
    }

    private DriverManagerDataSource database() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:scrap_files_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        execute(source, new ClassPathResource("db/schema.sql").getContentAsString(StandardCharsets.UTF_8));
        execute(source, new FileSystemResource("docs/database/upgrade_pcb_scrap.sql").getContentAsString(StandardCharsets.UTF_8));
        var jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO scrap_task (id,pcb_name,board_position,scrap_reason,inventory_quantity,storage_location,project_no,
                    project_name,substrate_version,substrate_supplier,processing_method_code,pcb_type,task_status,
                    creator_employee_no,creator_name,assigned_employee_nos)
                VALUES (7,'报废PCB','A-11','损坏',3,'W01','P-7','电池项目','V2','供应商','METHOD','BMU','WAREHOUSE_PROCESSING','PLAN','计划员','WAREHOUSE')
                """);
        jdbc.execute("""
                CREATE TABLE scrap_task_attachment (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, delete_status TINYINT NOT NULL DEFAULT 0,
                    task_id BIGINT NOT NULL, file_category VARCHAR(32) NOT NULL, file_id VARCHAR(64) NOT NULL UNIQUE,
                    file_name VARCHAR(512) NOT NULL, file_size BIGINT NOT NULL, resource_path VARCHAR(1024) NOT NULL,
                    uploaded_by_employee_no VARCHAR(64) NOT NULL, uploaded_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY (task_id) REFERENCES scrap_task(id)
                )
                """);
        jdbc.update("INSERT INTO review_file (id,task_id,file_category,file_id,file_name,file_size,file_format,md5,resource_path,is_latest,uploaded_by_employee_no) "
                + "VALUES (100,7,'PCB','review-uuid','review.pcb',1,'pcb','md5','/review',TRUE,'DESIGNER')");
        return source;
    }

    private void migrate(DriverManagerDataSource source) throws Exception {
        String sql = new FileSystemResource("docs/database/migrate_scrap_attachments_to_review_file.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        // H2 用正则获取文件扩展名，其他插入、校验和旧表清理均执行同一份生产 SQL。
        sql = sql.replace("START TRANSACTION;", "BEGIN;")
                .replace("LOWER(SUBSTRING_INDEX(attachment.file_name, '.', -1))", "LOWER(REGEXP_REPLACE(attachment.file_name, '^.*[.]', ''))");
        execute(source, sql);
    }

    private void execute(DriverManagerDataSource source, String sql) {
        var scripts = new ResourceDatabasePopulator(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        scripts.setSqlScriptEncoding("UTF-8");
        scripts.execute(source);
    }
}
