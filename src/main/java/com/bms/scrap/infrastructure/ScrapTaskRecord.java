package com.bms.scrap.infrastructure;

import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapStatus;

/** 新增报废单的持久化参数，主键由独立的 scrap_task 表生成。 */
public class ScrapTaskRecord {
    private Long id;
    private final Form form;
    private final ScrapStatus status;
    private final String creatorEmployeeNo;
    private final String creatorName;
    private final String assignedEmployeeNos;

    public ScrapTaskRecord(Form form, ScrapStatus status, String creatorEmployeeNo, String creatorName,
                           String assignedEmployeeNos) {
        this.form = form;
        this.status = status;
        this.creatorEmployeeNo = creatorEmployeeNo;
        this.creatorName = creatorName;
        this.assignedEmployeeNos = assignedEmployeeNos;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Form getForm() { return form; }
    public ScrapStatus getStatus() { return status; }
    public String getCreatorEmployeeNo() { return creatorEmployeeNo; }
    public String getCreatorName() { return creatorName; }
    public String getAssignedEmployeeNos() { return assignedEmployeeNos; }
}
