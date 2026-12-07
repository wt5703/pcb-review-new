package com.bms.review.interfaces;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import com.bms.common.TraceIdFilter;
import com.bms.identity.infrastructure.UserCenterFeignClient;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-29
 * @description 验证白名单列表按单一关键词匹配工号或姓名，并返回稳定的分页响应。
 */
@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class ReviewerWhitelistControllerIntegrationTest {
    @Autowired
    private WebApplicationContext webApplicationContext;
    @Autowired
    private MockMvc mvc;
    @MockBean
    private UserCenterFeignClient userCenter;

    @Test
    void shouldPageAndSearchReviewerWhitelistByEmployeeNoOrName() throws Exception {
        when(userCenter.queryDictCode("LEAPENERGY_PCB", "PCB-REVIEW-ROLE", "EMC"))
                .thenReturn(new UserCenterFeignClient.RestResult(0, new UserCenterFeignClient.DictEntry("电磁兼容评审")));
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).addFilters(new TraceIdFilter()).build();
        mockMvc.perform(post("/reviewer-whitelists/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"keyword\":\"BMS009\",\"pageNum\":1,\"pageSize\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.msg").value("成功"))
                .andExpect(jsonPath("$.data.pageNum").value(1))
                .andExpect(jsonPath("$.data.items[0].employeeNo").value("BMS009"))
                .andExpect(jsonPath("$.data.items[0].reviewRoles[0].code").value("EMC"))
                .andExpect(jsonPath("$.data.items[0].reviewRoles[0].name").value("电磁兼容评审"));

        mockMvc.perform(post("/reviewer-whitelists/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"keyword\":\"BMS009\",\"pageNum\":2,\"pageSize\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.pageNum").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(0));

        mockMvc.perform(post("/reviewer-whitelists/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"keyword\":\"张腾瑜\",\"pageNum\":1,\"pageSize\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].displayName").value("张腾瑜"));
    }

    @Test
    void shouldGroupWhitelistPeopleByReviewRole() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).addFilters(new TraceIdFilter()).build();
        mockMvc.perform(get("/reviewer-whitelists/people"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.HARDWARE[0].employeeNo").value("BMS002"))
                .andExpect(jsonPath("$.data.HARDWARE[0].reviewRoles[0]").value("HARDWARE"))
                .andExpect(jsonPath("$.data.EMC[0].employeeNo").value("BMS009"))
                .andExpect(jsonPath("$.data.HARDWARE_EXPERT").doesNotExist());
    }

    @Test
    void shouldAddAndRemoveWhitelistRoleUsingReviewRoleCode() throws Exception {
        mvc.perform(post("/reviewer-whitelists").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleEmployeeNos\":[{\"reviewRole\":\"EMC\",\"employeeNos\":[\"BMS002\"]}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdCount").value(1));
        String body = mvc.perform(get("/reviewer-whitelists/people"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.EMC[0].employeeNo").value("BMS002"))
                .andReturn().getResponse().getContentAsString();
        Number personId = com.jayway.jsonpath.JsonPath.read(body, "$.data.EMC[0].id");
        mvc.perform(delete("/reviewer-whitelists/{id}/roles/EMC", personId)).andExpect(status().isOk());
        mvc.perform(get("/reviewer-whitelists/people"))
                .andExpect(jsonPath("$.data.EMC[0].employeeNo").value("BMS009"))
                .andExpect(jsonPath("$.data.HARDWARE[0].employeeNo").value("BMS002"));
    }
}
