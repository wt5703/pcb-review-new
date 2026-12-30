package com.bms.scrap.infrastructure;

import com.bms.scrap.domain.ScrapModels.Action;
import com.bms.file.domain.FileCategory;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Result;
import com.bms.scrap.domain.ScrapStatus;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 读取和锁定任务主表中的报废任务，并维护报废附件和追加式流转日志。 */
@Mapper
public interface ScrapTaskMapper {
    String TYPE = "PCB_SCRAP";
    String ACTIVE = "delete_status=0 AND review_type='" + TYPE + "' ";
    String SUMMARY_COLUMNS = "id, task_name AS pcbName, scrap_board_position AS boardPosition, project_no AS projectNo, "
            + "project_name AS projectName, task_status AS status, designer_employee_no AS creatorEmployeeNo, "
            + "designer_name AS creatorName, created_at AS createdAt, version ";
    String DETAILS = ", scrap_reason AS scrapReason, scrap_inventory_quantity AS inventoryQuantity, "
            + "scrap_storage_location AS storageLocation, scrap_substrate_version AS substrateVersion, "
            + "scrap_substrate_supplier AS substrateSupplier, scrap_processing_method AS processingMethodCode, "
            + "pcb_type AS pcbType, scrap_warehouse_result AS warehouseResult, updated_at AS updatedAt ";
    String FILTER = "<where>" + ACTIVE
            + "<if test='statuses != null and !statuses.isEmpty()'>AND task_status IN "
            + "<foreach collection='statuses' item='status' open='(' separator=',' close=')'>#{status}</foreach></if>"
            + "<if test='projectNo != null and !projectNo.isBlank()'>AND LOCATE(#{projectNo}, project_no) &gt; 0 </if>"
            + "<if test='projectName != null and !projectName.isBlank()'>AND LOCATE(#{projectName}, project_name) &gt; 0 </if>"
            + "</where>";

    @Update("UPDATE review_task SET task_name=#{form.pcbName}, design_name=#{form.pcbName}, project_no=#{form.projectNo}, "
            + "project_name=#{form.projectName}, pcb_type=#{form.pcbType}, scrap_board_position=#{form.boardPosition}, "
            + "scrap_reason=#{form.scrapReason}, scrap_inventory_quantity=#{form.inventoryQuantity}, "
            + "scrap_storage_location=#{form.storageLocation}, scrap_substrate_version=#{form.substrateVersion}, "
            + "scrap_substrate_supplier=#{form.substrateSupplier}, scrap_processing_method=#{form.processingMethodCode}, "
            + "version=version+1, updated_at=CURRENT_TIMESTAMP WHERE " + ACTIVE + "AND id=#{id}")
    int updateForm(@Param("id") long id, @Param("form") Form form);

    @Update("UPDATE review_task SET task_status=#{status}, scrap_warehouse_result=#{result,jdbcType=VARCHAR}, "
            + "assigned_reviewer_employee_nos=#{nextOperators}, version=version+1, updated_at=CURRENT_TIMESTAMP "
            + "WHERE " + ACTIVE + "AND id=#{id}")
    int transition(@Param("id") long id, @Param("status") ScrapStatus status, @Param("result") Result result,
                   @Param("nextOperators") String nextOperators);

    @Select("SELECT " + SUMMARY_COLUMNS + DETAILS + "FROM review_task WHERE " + ACTIVE + "AND id=#{id}")
    Task find(long id);

    @Select("SELECT " + SUMMARY_COLUMNS + DETAILS + "FROM review_task WHERE " + ACTIVE + "AND id=#{id} FOR UPDATE")
    Task lock(long id);

    @Select("<script>SELECT " + SUMMARY_COLUMNS + "FROM review_task " + FILTER
            + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<Summary> page(@Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
                       @Param("projectName") String projectName, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM review_task " + FILTER + "</script>")
    long count(@Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
               @Param("projectName") String projectName);

    @Insert("INSERT INTO scrap_task_flow_record (task_id, action_code, operate_employee_no, flow_comment, "
            + "from_status, to_status, next_operator_employee_nos, warehouse_result) VALUES "
            + "(#{taskId},#{action},#{operator},#{comment},#{fromStatus,jdbcType=VARCHAR},#{toStatus},"
            + "#{nextOperators},#{result,jdbcType=VARCHAR})")
    int insertFlow(@Param("taskId") long taskId, @Param("action") Action action, @Param("operator") String operator,
                   @Param("comment") String comment, @Param("fromStatus") ScrapStatus fromStatus,
                   @Param("toStatus") ScrapStatus toStatus, @Param("nextOperators") String nextOperators,
                   @Param("result") Result result);

    @Select("SELECT action_code AS action, operate_employee_no AS operator, flow_comment AS comment, "
            + "from_status AS fromStatus, to_status AS toStatus, next_operator_employee_nos AS nextOperators, "
            + "warehouse_result AS warehouseResult, created_at AS operatedAt FROM scrap_task_flow_record "
            + "WHERE task_id=#{taskId} AND delete_status=0 ORDER BY id")
    List<Flow> flows(long taskId);

    @Insert("INSERT INTO scrap_task_attachment (task_id, file_category, file_id, file_name, file_size, resource_path, uploaded_by_employee_no) "
            + "VALUES (#{taskId}, #{type}, #{fileId}, #{fileName}, #{fileSize}, #{resourcePath}, #{operator})")
    int insertFile(@Param("taskId") long taskId, @Param("type") FileCategory type, @Param("fileId") String fileId,
                   @Param("fileName") String fileName, @Param("fileSize") long fileSize, @Param("resourcePath") String resourcePath,
                   @Param("operator") String operator);

    String ATTACHMENT_COLUMNS = "id, task_id AS taskId, file_id AS fileId, file_category AS type, file_name AS fileName, file_size AS fileSize, "
            + "resource_path AS resourcePath, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt ";

    @Select("SELECT " + ATTACHMENT_COLUMNS + "FROM scrap_task_attachment WHERE delete_status=0 AND task_id=#{taskId} ORDER BY id")
    List<Attachment> files(long taskId);

    @Select("SELECT " + ATTACHMENT_COLUMNS + "FROM scrap_task_attachment WHERE delete_status=0 AND file_id=#{fileId}")
    Attachment fileByUuid(String fileId);

    @Update("UPDATE scrap_task_attachment SET delete_status=1 WHERE task_id=#{taskId} AND file_id=#{fileId} AND delete_status=0")
    int removeFile(@Param("taskId") long taskId, @Param("fileId") String fileId);

    record Summary(long id, String pcbName, String boardPosition, String projectNo, String projectName,
                   ScrapStatus status, String creatorEmployeeNo, String creatorName, LocalDateTime createdAt, long version) { }

    record Task(long id, String pcbName, String boardPosition, String projectNo, String projectName, ScrapStatus status,
                String creatorEmployeeNo, String creatorName, LocalDateTime createdAt, long version, String scrapReason,
                Integer inventoryQuantity, String storageLocation, String substrateVersion, String substrateSupplier,
                String processingMethodCode, String pcbType, Result warehouseResult, LocalDateTime updatedAt) { }

    record Flow(Action action, String operator, String comment, ScrapStatus fromStatus, ScrapStatus toStatus,
                String nextOperators, Result warehouseResult, LocalDateTime operatedAt) { }

    record Attachment(long id, long taskId, String fileId, FileCategory type, String fileName, long fileSize, String resourcePath,
                      String uploadedByEmployeeNo, LocalDateTime uploadedAt) { }
}
