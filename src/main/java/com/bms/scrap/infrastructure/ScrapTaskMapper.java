package com.bms.scrap.infrastructure;

import com.bms.scrap.domain.ScrapModels.Action;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Result;
import com.bms.scrap.domain.ScrapStatus;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 独立维护 scrap_task 报废单和追加式流转日志，附件统一通过 ReviewFileMapper 维护。 */
@Mapper
public interface ScrapTaskMapper {
    String ACTIVE = "delete_status=0 ";
    String SUMMARY_COLUMNS = "id, pcb_name AS pcbName, board_position AS boardPosition, project_no AS projectNo, "
            + "project_name AS projectName, task_status AS status, creator_employee_no AS creatorEmployeeNo, "
            + "creator_name AS creatorName, created_at AS createdAt, version ";
    String DETAILS = ", scrap_reason AS scrapReason, inventory_quantity AS inventoryQuantity, "
            + "storage_location AS storageLocation, substrate_version AS substrateVersion, status_code AS statusCode, "
            + "substrate_supplier AS substrateSupplier, processing_method_code AS processingMethodCode, "
            + "pcb_type AS pcbType, warehouse_result AS warehouseResult, updated_at AS updatedAt ";
    String FILTER = "<where>" + ACTIVE
            + "<if test='statuses != null and !statuses.isEmpty()'>AND task_status IN "
            + "<foreach collection='statuses' item='status' open='(' separator=',' close=')'>#{status}</foreach></if>"
            + "<if test='projectNo != null and !projectNo.isBlank()'>AND LOCATE(#{projectNo}, project_no) &gt; 0 </if>"
            + "<if test='projectName != null and !projectName.isBlank()'>AND LOCATE(#{projectName}, project_name) &gt; 0 </if>"
            + "</where>";
    /** 发起人只处理自己的重提/确认节点，角色人员只处理当前角色对应的节点。 */
    String MY_TASK_FILTER = " AND ((creator_employee_no=#{employeeNo} "
            + "AND task_status IN ('PENDING_INITIATION', 'CREATOR_CONFIRMING')) "
            + "<if test='roleStatuses != null and !roleStatuses.isEmpty()'>OR task_status IN "
            + "<foreach collection='roleStatuses' item='status' open='(' separator=',' close=')'>#{status}</foreach></if>) ";

    @Insert("INSERT INTO scrap_task (pcb_name, board_position, scrap_reason, inventory_quantity, storage_location, "
            + "project_no, project_name, substrate_version, status_code, substrate_supplier, processing_method_code, pcb_type, "
            + "task_status, creator_employee_no, creator_name, assigned_employee_nos) VALUES "
            + "(#{form.pcbName}, #{form.boardPosition}, #{form.scrapReason}, #{form.inventoryQuantity}, #{form.storageLocation}, "
            + "#{form.projectNo}, #{form.projectName,jdbcType=VARCHAR}, #{form.substrateVersion}, #{form.statusCode}, #{form.substrateSupplier}, "
            + "#{form.processingMethodCode}, #{form.pcbType}, #{status}, #{creatorEmployeeNo}, #{creatorName}, #{assignedEmployeeNos})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ScrapTaskRecord record);

    @Update("UPDATE scrap_task SET pcb_name=#{form.pcbName}, project_no=#{form.projectNo}, "
            + "project_name=#{form.projectName,jdbcType=VARCHAR}, pcb_type=#{form.pcbType}, board_position=#{form.boardPosition}, "
            + "scrap_reason=#{form.scrapReason}, inventory_quantity=#{form.inventoryQuantity}, "
            + "storage_location=#{form.storageLocation}, substrate_version=#{form.substrateVersion}, status_code=#{form.statusCode}, "
            + "substrate_supplier=#{form.substrateSupplier}, processing_method_code=#{form.processingMethodCode}, "
            + "version=version+1, updated_at=CURRENT_TIMESTAMP WHERE " + ACTIVE + "AND id=#{id}")
    int updateForm(@Param("id") long id, @Param("form") Form form);

    @Update("UPDATE scrap_task SET task_status=#{status}, warehouse_result=#{result,jdbcType=VARCHAR}, "
            + "assigned_employee_nos=#{nextOperators}, version=version+1, updated_at=CURRENT_TIMESTAMP "
            + "WHERE " + ACTIVE + "AND id=#{id}")
    int transition(@Param("id") long id, @Param("status") ScrapStatus status, @Param("result") Result result,
                   @Param("nextOperators") String nextOperators);

    @Select("SELECT " + SUMMARY_COLUMNS + DETAILS + "FROM scrap_task WHERE " + ACTIVE + "AND id=#{id}")
    Task find(long id);

    @Select("SELECT " + SUMMARY_COLUMNS + DETAILS + "FROM scrap_task WHERE " + ACTIVE + "AND id=#{id} FOR UPDATE")
    Task lock(long id);

    @Select("<script>SELECT " + SUMMARY_COLUMNS + "FROM scrap_task " + FILTER
            + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<Summary> page(@Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
                       @Param("projectName") String projectName, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM scrap_task " + FILTER + "</script>")
    long count(@Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
               @Param("projectName") String projectName);

    @Select("<script>SELECT " + SUMMARY_COLUMNS + "FROM scrap_task " + FILTER + MY_TASK_FILTER
            + "ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<Summary> pageMyTasks(@Param("employeeNo") String employeeNo, @Param("roleStatuses") List<ScrapStatus> roleStatuses,
                              @Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
                              @Param("projectName") String projectName, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM scrap_task " + FILTER + MY_TASK_FILTER + "</script>")
    long countMyTasks(@Param("employeeNo") String employeeNo, @Param("roleStatuses") List<ScrapStatus> roleStatuses,
                      @Param("statuses") List<ScrapStatus> statuses, @Param("projectNo") String projectNo,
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

    record Summary(long id, String pcbName, String boardPosition, String projectNo, String projectName,
                   ScrapStatus status, String creatorEmployeeNo, String creatorName, LocalDateTime createdAt, long version) { }

    record Task(long id, String pcbName, String boardPosition, String projectNo, String projectName, ScrapStatus status,
                String creatorEmployeeNo, String creatorName, LocalDateTime createdAt, long version, String scrapReason,
                Integer inventoryQuantity, String storageLocation, String substrateVersion, String statusCode, String substrateSupplier,
                String processingMethodCode, String pcbType, Result warehouseResult, LocalDateTime updatedAt) { }

    record Flow(Action action, String operator, String comment, ScrapStatus fromStatus, ScrapStatus toStatus,
                String nextOperators, Result warehouseResult, LocalDateTime operatedAt) { }

}
