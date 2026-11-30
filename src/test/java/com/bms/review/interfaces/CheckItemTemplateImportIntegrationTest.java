package com.bms.review.interfaces;

import com.bms.review.domain.CheckTemplateType;
import com.bms.review.infrastructure.CheckItemTemplateMapper;
import com.bms.review.infrastructure.CheckItemTemplateRecord;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证新增模板类型的 HTTP 绑定、三级持久化及按类型隔离的确认替换。 */
@SpringBootTest
@AutoConfigureMockMvc
@com.bms.TestDatabase
class CheckItemTemplateImportIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired CheckItemTemplateMapper templates;

    @ParameterizedTest
    @EnumSource(value = CheckTemplateType.class, names = {"EMC", "PROCESS", "STRUCTURE"})
    void importsAndReplacesOnlySelectedTemplateType(CheckTemplateType type) throws Exception {
        // 其他四种类型已有模板时，目标类型仍可首次导入。
        List<String> otherTypes = List.of("PCB", "SCHEMATIC", "EMC", "PROCESS", "STRUCTURE").stream()
                .filter(value -> !value.equals(type.name())).toList();
        long id = 9800;
        for (String other : otherTypes) {
            jdbc.update("INSERT INTO check_item_template(id,review_type,item_name) VALUES(?,?,?)", id++, other, other + "已有模板");
        }
        mvc.perform(get("/dictionaries/pcb-branch-options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.templateTypes[*].code").value(org.hamcrest.Matchers.hasItems("EMC", "PROCESS", "STRUCTURE")));
        mvc.perform(get("/check-item-templates/existence").param("reviewType", type.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.exists").value(false));
        mvc.perform(multipart("/check-item-templates/import").file(workbook("检查间距1.5mm"))
                        .param("reviewType", type.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.createdCount").value(4));

        List<CheckItemTemplateRecord> original = templates.findAll(type.name());
        CheckItemTemplateRecord root = original.stream().filter(row -> row.getParentId() == null).findFirst().orElseThrow();
        CheckItemTemplateRecord category = original.stream().filter(row -> root.getId().equals(row.getParentId())).findFirst().orElseThrow();
        assertThat(original).hasSize(4).allSatisfy(row -> assertThat(row.getReviewType()).isEqualTo(type.name()));
        assertThat(original.stream().filter(row -> category.getId().equals(row.getParentId())).toList())
                .extracting(CheckItemTemplateRecord::getItemName).containsExactly("检查间距1.5mm", "检查连接");
        mvc.perform(get("/check-item-templates").param("reviewType", type.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewType").value(type.name()))
                .andExpect(jsonPath("$.data.categories[0].category.itemName").value("通用"))
                .andExpect(jsonPath("$.data.categories[0].items[0].items.length()").value(2));
        mvc.perform(get("/check-item-templates/existence").param("reviewType", type.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.exists").value(true));

        mvc.perform(multipart("/check-item-templates/import").file(workbook("更新检查内容"))
                        .param("reviewType", type.name()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_REQUEST"));
        assertThat(templates.findAll(type.name())).extracting(CheckItemTemplateRecord::getId)
                .containsExactlyElementsOf(original.stream().map(CheckItemTemplateRecord::getId).toList());
        mvc.perform(multipart("/check-item-templates/import").file(workbook("更新检查内容"))
                        .param("reviewType", type.name()).param("confirmed", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.replacedCount").value(4));
        assertThat(templates.findAll(type.name())).extracting(CheckItemTemplateRecord::getItemName)
                .contains("更新检查内容").doesNotContain("检查间距1.5mm");
        for (String other : otherTypes) {
            assertThat(templates.findAll(other)).singleElement()
                    .satisfies(row -> assertThat(row.getItemName()).isEqualTo(other + "已有模板"));
        }
    }

    private MockMultipartFile workbook(String item) throws Exception {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("通用");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("类别"); header.createCell(1).setCellValue("检查项");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("检查大类");
            row.createCell(1).setCellValue("1." + item + "\n2.检查连接");
            workbook.write(output);
            return new MockMultipartFile("file", "template.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", output.toByteArray());
        }
    }
}
