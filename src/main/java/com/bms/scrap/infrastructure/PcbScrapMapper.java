package com.bms.scrap.infrastructure;

import com.bms.scrap.domain.PcbScrapMaterial;
import com.bms.scrap.domain.PcbScrapStatus;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 持久化 PCB 报废任务和流转记录，写操作由业务事务串行处理。 */
@Mapper
public interface PcbScrapMapper {
    String COLUMNS = """
            id, material_no, board_position_no, scrap_reason, stock_quantity, storage_location, project_name,
            board_version, material_status, board_supplier, handling_method, scrap_type, status, creator_employee_no,
            version, return_slip_id, return_slip_name, return_slip_path, created_at, updated_at
            """;
    String VISIBLE_TASKS = """
            FROM pcb_scrap_task WHERE delete_status=0
            <choose>
                <when test="pendingOnly">
                    AND ((creator_employee_no=#{employeeNo} AND status IN ('RETURNED','PENDING_FINISH'))
                    <if test="!pendingStatuses.isEmpty()">
                        OR status IN <foreach collection="pendingStatuses" item="status" open="(" separator="," close=")">#{status}</foreach>
                    </if>)
                </when>
                <when test="!readAll">AND creator_employee_no=#{employeeNo}</when>
            </choose>
            """;

    @Insert("""
            INSERT INTO pcb_scrap_task (material_no, board_position_no, scrap_reason, stock_quantity, storage_location,
                project_name, board_version, material_status, board_supplier, handling_method, scrap_type, status, creator_employee_no)
            VALUES (#{data.materialNo}, #{data.boardPositionNo}, #{data.scrapReason}, #{data.stockQuantity}, #{data.storageLocation},
                #{data.projectName}, #{data.boardVersion}, #{data.materialStatus}, #{data.boardSupplier}, #{data.handlingMethod},
                #{data.scrapType}, 'PENDING_RND_REVIEW', #{employeeNo})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id")
    int insert(@Param("data") PcbScrapMaterial data, @Param("employeeNo") String employeeNo, @Param("key") TaskKey key);

    @Select("SELECT " + COLUMNS + " FROM pcb_scrap_task WHERE id=#{id} AND delete_status=0")
    TaskRecord find(long id);

    @Select("SELECT " + COLUMNS + " FROM pcb_scrap_task WHERE id=#{id} AND delete_status=0 FOR UPDATE")
    TaskRecord lock(long id);

    @Select("<script>SELECT COUNT(*) " + VISIBLE_TASKS + "</script>")
    long count(String employeeNo, boolean readAll, boolean pendingOnly, List<PcbScrapStatus> pendingStatuses);

    @Select("<script>SELECT " + COLUMNS + VISIBLE_TASKS + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<TaskRecord> list(String employeeNo, boolean readAll, boolean pendingOnly, List<PcbScrapStatus> pendingStatuses,
                          int limit, long offset);

    @Update("UPDATE pcb_scrap_task SET status=#{status}, version=version+1, updated_at=CURRENT_TIMESTAMP WHERE id=#{id} AND delete_status=0")
    int updateStatus(long id, PcbScrapStatus status);

    @Update("""
            UPDATE pcb_scrap_task SET material_no=#{data.materialNo}, board_position_no=#{data.boardPositionNo},
                scrap_reason=#{data.scrapReason}, stock_quantity=#{data.stockQuantity}, storage_location=#{data.storageLocation},
                project_name=#{data.projectName}, board_version=#{data.boardVersion}, material_status=#{data.materialStatus},
                board_supplier=#{data.boardSupplier}, handling_method=#{data.handlingMethod}, scrap_type=#{data.scrapType},
                status='PENDING_RND_REVIEW', version=version+1, updated_at=CURRENT_TIMESTAMP WHERE id=#{id} AND delete_status=0
            """)
    int resubmit(long id, PcbScrapMaterial data);

    @Update("""
            UPDATE pcb_scrap_task SET return_slip_id=#{resourceId}, return_slip_name=#{fileName}, return_slip_path=#{resourcePath},
                status='PENDING_FINISH', version=version+1, updated_at=CURRENT_TIMESTAMP WHERE id=#{id} AND delete_status=0
            """)
    int submitReturnSlip(long id, String resourceId, String fileName, String resourcePath);

    @Insert("""
            INSERT INTO pcb_scrap_flow (task_id, action, from_status, to_status, operator_employee_no, review_comment)
            VALUES (#{taskId}, #{action}, #{fromStatus}, #{toStatus}, #{employeeNo}, #{comment})
            """)
    int appendFlow(long taskId, String action, PcbScrapStatus fromStatus, PcbScrapStatus toStatus,
                   String employeeNo, String comment);

    @Select("""
            SELECT id, action, from_status, to_status, operator_employee_no, review_comment, created_at
            FROM pcb_scrap_flow WHERE task_id=#{taskId} AND delete_status=0 ORDER BY id
            """)
    List<FlowRecord> flow(long taskId);

    final class TaskKey {
        private Long id;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
    }

    record TaskRecord(long id, String materialNo, String boardPositionNo, String scrapReason, long stockQuantity,
                      String storageLocation, String projectName, String boardVersion, String materialStatus,
                      String boardSupplier, String handlingMethod, String scrapType, PcbScrapStatus status,
                      String creatorEmployeeNo, long version, String returnSlipId, String returnSlipName,
                      String returnSlipPath, LocalDateTime createdAt, LocalDateTime updatedAt) {
        public PcbScrapMaterial material() {
            return new PcbScrapMaterial(materialNo, boardPositionNo, scrapReason, stockQuantity, storageLocation,
                    projectName, boardVersion, materialStatus, boardSupplier, handlingMethod, scrapType);
        }
    }

    record FlowRecord(long id, String action, PcbScrapStatus fromStatus, PcbScrapStatus toStatus,
                      String operatorEmployeeNo, String comment, LocalDateTime createdAt) { }
}
