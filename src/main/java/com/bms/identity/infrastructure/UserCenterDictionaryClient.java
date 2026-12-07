package com.bms.identity.infrastructure;

import feign.FeignException;
import org.springframework.stereotype.Component;

import static com.bms.identity.infrastructure.UserCenterUserProfileClient.PCB_APPLICATION_CODE;

/** 查询用户中心的 PCB 字典名称，保留调用方对缺失字典项的展示规则。 */
@Component
public class UserCenterDictionaryClient {
    public static final String CHANGE_REASON = "PCB-CHANGE-REASON";
    public static final String DESIGN_TYPE = "PCB-DESIGN-TYPE";
    public static final String REVIEW_ROLE = "PCB-REVIEW-ROLE";

    private final UserCenterFeignClient feignClient;

    public UserCenterDictionaryClient(UserCenterFeignClient feignClient) {
        this.feignClient = feignClient;
    }

    public String findName(String item, String code) {
        if (code == null || code.isBlank()) return null;
        try {
            var response = feignClient.queryDictCode(PCB_APPLICATION_CODE, item, code);
            if (response == null || !Integer.valueOf(0).equals(response.code()) || response.data() == null) return null;
            String name = response.data().name();
            return name == null || name.isBlank() ? null : name;
        } catch (FeignException ignored) {
            return null;
        }
    }
}
