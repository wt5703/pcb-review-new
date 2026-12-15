package com.bms.review.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.identity.domain.SystemRole;
import com.bms.identity.infrastructure.UserCenterDictionaryClient;
import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.AssignableReviewerRecord;
import com.bms.review.infrastructure.ReviewerWhitelistMapper;
import com.bms.review.infrastructure.ReviewerWhitelistRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-22
 * @description 统一维护白名单人员及其多个评审角色，供人员选择、校验及目录解析使用。
 */
@Service
public class ReviewerWhitelistApplicationService {
    private static final List<ReviewRole> SUPPORTED_ROLE_ORDER = List.of(
            ReviewRole.HARDWARE,
            ReviewRole.EMC,
            ReviewRole.STRUCTURE,
            ReviewRole.PROCESS,
            ReviewRole.PCB,
            ReviewRole.PLANNING,
            ReviewRole.RND,
            ReviewRole.SCRAP_PROCESS,
            ReviewRole.QUALITY,
            ReviewRole.WAREHOUSE);
    private static final Set<ReviewRole> SUPPORTED_ROLES = Set.copyOf(SUPPORTED_ROLE_ORDER);

    private final ReviewerWhitelistMapper whitelistMapper;
    private final UserCenterUserProfileClient userProfileClient;
    private final UserCenterDictionaryClient dictionaryClient;

    public ReviewerWhitelistApplicationService(ReviewerWhitelistMapper whitelistMapper,
                                               UserCenterUserProfileClient userProfileClient,
                                               UserCenterDictionaryClient dictionaryClient) {
        this.whitelistMapper = whitelistMapper;
        this.userProfileClient = userProfileClient;
        this.dictionaryClient = dictionaryClient;
    }

    /**
     * @author 王涛
     * @date 2026-09-22
     * @description 批量新增评审白名单映射。相同角色和工号的重复请求幂等忽略，避免产生重复数据。
     */
    @Transactional
    public SaveResult add(List<RoleEmployeeNos> roleEmployeeNos, String operatorEmployeeNo) {
        if (roleEmployeeNos == null || roleEmployeeNos.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "至少需要提供一类评审人员白名单");
        }
        Set<ReviewRole> duplicateRoles = roleEmployeeNos.stream().map(RoleEmployeeNos::reviewRole).collect(Collectors.toSet());
        if (duplicateRoles.size() != roleEmployeeNos.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一评审角色只能提交一次");
        }
        int createdCount = 0;
        for (RoleEmployeeNos roleEmployeeNo : roleEmployeeNos) {
            if (!SUPPORTED_ROLES.contains(roleEmployeeNo.reviewRole())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "不支持此白名单角色");
            }
            String reviewRoleCode = roleEmployeeNo.reviewRole().name();
            Set<String> employeeNos = roleEmployeeNo.employeeNos().stream()
                    .map(String::trim)
                    .collect(Collectors.toSet());
            if (employeeNos.size() != roleEmployeeNo.employeeNos().size()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一角色下员工工号不能重复");
            }
            for (String employeeNo : employeeNos) {
                // 锁定人员，串行处理该人员的角色增删，避免并发删除最后一个角色时状态不一致。
                ReviewerWhitelistRecord person = whitelistMapper.lockByEmployeeNo(employeeNo);
                ReviewerWhitelistRecord existingRole = whitelistMapper.lockActiveRole(reviewRoleCode, employeeNo);
                if (person == null) {
                    person = new ReviewerWhitelistRecord();
                    person.setEmployeeNo(employeeNo);
                    person.setCreatedByEmployeeNo(operatorEmployeeNo);
                    // 人员资料只保存一份；新增时从用户中心取得，后续查询直接使用本地资料。
                    fillProfile(person);
                    whitelistMapper.insert(person);
                } else if (Boolean.TRUE.equals(person.getDeleted())) {
                    fillProfile(person);
                    whitelistMapper.restore(person);
                } else if (fillProfile(person)) {
                    whitelistMapper.updateProfile(person);
                }
                if (existingRole == null) {
                    whitelistMapper.addOrRestoreRole(employeeNo, reviewRoleCode, operatorEmployeeNo);
                    createdCount++;
                }
            }
        }
        return new SaveResult(createdCount, views());
    }

    @Transactional
    public DeleteResult remove(Long id, String employeeNo, String operatorEmployeeNo) {
        boolean hasId = id != null;
        boolean hasEmployeeNo = employeeNo != null && !employeeNo.isBlank();
        if (hasId == hasEmployeeNo) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "删除白名单时必须且只能传主键 id 或员工工号 employeeNo");
        }
        ReviewerWhitelistRecord person = hasId ? whitelistMapper.lockActiveById(id) : whitelistMapper.lockByEmployeeNo(employeeNo.trim());
        if (person == null || Boolean.TRUE.equals(person.getDeleted())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "未找到可删除的白名单人员");
        }
        int deletedCount = whitelistMapper.logicDeleteById(person.getId(), operatorEmployeeNo);
        if (deletedCount == 0) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "未找到可删除的白名单记录");
        }
        whitelistMapper.logicDeleteRolesByEmployeeNo(person.getEmployeeNo(), operatorEmployeeNo);
        return new DeleteResult(deletedCount);
    }

    /** 删除一个人的指定角色；最后一个角色删除时同时停用人员记录。 */
    @Transactional
    public DeleteResult removeRole(long id, ReviewRole role, String operatorEmployeeNo) {
        ReviewerWhitelistRecord person = whitelistMapper.lockActiveById(id);
        if (person == null || role == null || whitelistMapper.logicDeleteRole(person.getEmployeeNo(), role.name(), operatorEmployeeNo) == 0) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "未找到可删除的白名单角色");
        }
        if (whitelistMapper.countActiveRoles(person.getEmployeeNo()) == 0) {
            whitelistMapper.logicDeleteById(id, operatorEmployeeNo);
        }
        return new DeleteResult(1);
    }

    public List<RoleEmployeeNosView> views() {
        Map<ReviewRole, List<String>> employeeNosByRole = whitelistMapper.findAll().stream()
                .collect(Collectors.groupingBy(record -> ReviewRole.valueOf(record.getReviewRole()),
                        Collectors.mapping(ReviewerWhitelistRecord::getEmployeeNo, Collectors.toList())));
        return SUPPORTED_ROLE_ORDER.stream()
                .filter(employeeNosByRole::containsKey)
                .map(role -> new RoleEmployeeNosView(role, List.copyOf(employeeNosByRole.get(role))))
                .toList();
    }

    /**
     * 按人员分页，再批量加载该页人员的全部角色，确保分页总数和页大小均按人员计算。
     * 人员资料读取白名单快照，角色名称按当前页的不同角色查询字典。
     */
    public ReviewerWhitelistListPage listPage(ReviewerWhitelistQuery query) {
        ReviewerWhitelistQuery validQuery = query == null ? new ReviewerWhitelistQuery(null, null, null) : query;
        String keyword = validQuery.keyword() == null ? "" : validQuery.keyword().trim();
        int pageNum = normalizePageNum(validQuery.pageNum());
        int pageSize = normalizePageSize(validQuery.pageSize());
        long total = whitelistMapper.countByKeyword(keyword);
        long offset = (long) (pageNum - 1) * pageSize;
        List<ReviewerWhitelistRecord> people = total == 0 ? List.of() : whitelistMapper.findPageByKeyword(keyword, offset, pageSize);
        Map<String, List<ReviewRole>> rolesByEmployee = rolesByEmployee(people.stream().map(ReviewerWhitelistRecord::getEmployeeNo).toList());
        var roleViews = new EnumMap<ReviewRole, ReviewRoleView>(ReviewRole.class);
        List<ReviewerWhitelistListItem> items = people.stream()
                .map(person -> toView(person, rolesByEmployee.getOrDefault(person.getEmployeeNo(), List.of())))
                .map(person -> new ReviewerWhitelistListItem(person.id(), person.reviewRoles().stream()
                        .map(role -> roleViews.computeIfAbsent(role, this::reviewRoleView)).toList(), person.employeeNo(),
                        person.displayName(), person.email(), person.mobile(), person.deptName(), person.roles(), person.createdAt()))
                .toList();
        return new ReviewerWhitelistListPage(total, pageNum, pageSize, items);
    }

    private ReviewRoleView reviewRoleView(ReviewRole role) {
        String name = dictionaryClient.findName(UserCenterDictionaryClient.REVIEW_ROLE, role.name());
        return new ReviewRoleView(role.name(), name == null ? role.displayName() : name);
    }

    /**
     * 返回指定白名单职责下可被实际分配的人员。白名单自身即为人员目录，不再关联本地用户表。
     */
    public List<AssignableReviewerView> listAssignableUsers(List<ReviewRole> whitelistRoles) {
        if (whitelistRoles == null || whitelistRoles.isEmpty()) {
            return List.of();
        }
        List<String> roleCodes = whitelistRoles.stream().distinct().map(ReviewRole::name).toList();
        List<AssignableReviewerRecord> records = whitelistMapper.findAssignableUsersByRoles(roleCodes);
        Map<String, AssignableReviewerRecord> people = records.stream().collect(Collectors.toMap(
                AssignableReviewerRecord::getEmployeeNo, record -> record, (first, ignored) -> first, LinkedHashMap::new));
        Map<String, List<ReviewRole>> roles = rolesByEmployee(List.copyOf(people.keySet()));
        return people.values().stream().map(record -> AssignableReviewerView.from(record,
                roles.getOrDefault(record.getEmployeeNo(), List.of()))).toList();
    }

    public Map<ReviewRole, List<ReviewerWhitelistView>> listPeopleGroupedByRole() {
        List<ReviewerWhitelistRecord> records = whitelistMapper.findAll();
        Map<String, List<ReviewRole>> rolesByEmployee = records.stream().collect(Collectors.groupingBy(
                ReviewerWhitelistRecord::getEmployeeNo,
                Collectors.mapping(record -> ReviewRole.valueOf(record.getReviewRole()), Collectors.toList())));
        Map<ReviewRole, Map<String, ReviewerWhitelistRecord>> grouped = new LinkedHashMap<>();
        for (ReviewerWhitelistRecord record : records) {
            grouped.computeIfAbsent(ReviewRole.valueOf(record.getReviewRole()), key -> new LinkedHashMap<>())
                    .putIfAbsent(record.getEmployeeNo(), record);
        }
        Map<ReviewRole, List<ReviewerWhitelistView>> result = new LinkedHashMap<>();
        for (ReviewRole role : SUPPORTED_ROLE_ORDER) {
            Map<String, ReviewerWhitelistRecord> people = grouped.get(role);
            if (people == null) {
                continue;
            }
            result.put(role, people.values().stream()
                    .map(record -> toView(record, rolesByEmployee.getOrDefault(record.getEmployeeNo(), List.of())))
                    .toList());
        }
        return result;
    }

    private Map<String, List<ReviewRole>> rolesByEmployee(List<String> employeeNos) {
        if (employeeNos.isEmpty()) return Map.of();
        return whitelistMapper.findRolesByEmployeeNos(employeeNos).stream().collect(Collectors.groupingBy(
                ReviewerWhitelistRecord::getEmployeeNo,
                Collectors.mapping(record -> ReviewRole.valueOf(record.getReviewRole()), Collectors.toList())));
    }

    /** 白名单目录查询与维护共用同一应用服务，确保任务分配只读取本地已固化的人员资料。 */
    public WhitelistPersonView findByEmployeeNo(String employeeNo) {
        ReviewerWhitelistRecord record = whitelistMapper.findActiveByEmployeeNo(employeeNo);
        if (record == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "未找到白名单人员工号：" + employeeNo);
        }
        return WhitelistPersonView.from(record);
    }

    /**
     * 任务展示只读取本地白名单中已固化的人员资料，不访问用户中心。
     * 设计者等非白名单人员没有本地资料时保留任务中已有姓名，最终才回退显示员工工号。
     */
    public String findDisplayNameOrDefault(String employeeNo, String defaultName) {
        if (employeeNo == null || employeeNo.isBlank()) {
            return defaultName;
        }
        ReviewerWhitelistRecord record = whitelistMapper.findActiveByEmployeeNo(employeeNo);
        if (record != null && record.getDisplayName() != null && !record.getDisplayName().isBlank()) {
            return record.getDisplayName();
        }
        return defaultName == null || defaultName.isBlank() ? employeeNo : defaultName;
    }

    /** 批量返回任务页面需要的评审人资料，避免为每位评审人重复查询白名单。 */
    public Map<String, ReviewerProfile> findReviewerProfilesByEmployeeNos(List<String> employeeNos) {
        if (employeeNos == null || employeeNos.isEmpty()) {
            return Map.of();
        }
        List<String> distinctEmployeeNos = employeeNos.stream()
                .filter(employeeNo -> employeeNo != null && !employeeNo.isBlank())
                .distinct()
                .toList();
        if (distinctEmployeeNos.isEmpty()) {
            return Map.of();
        }
        return whitelistMapper.findActiveByEmployeeNos(distinctEmployeeNos).stream()
                .collect(Collectors.toMap(ReviewerWhitelistRecord::getEmployeeNo,
                        record -> new ReviewerProfile(
                                record.getDisplayName() == null || record.getDisplayName().isBlank()
                                        ? record.getEmployeeNo() : record.getDisplayName(),
                                record.getDepartmentName(), record.getEmail())));
    }

    /** 当前用户是否拥有用户中心 PCB 评审工具中配置的系统角色。 */
    public boolean hasSystemRole(String employeeNo, SystemRole systemRole) {
        if (employeeNo == null || employeeNo.isBlank() || systemRole == null) {
            return false;
        }
        ReviewerWhitelistRecord record = whitelistMapper.findActiveByEmployeeNo(employeeNo);
        return record != null && systemRoles(record.getRoles()).contains(systemRole.code());
    }

    public List<String> findSystemRoleEmployeeNos(SystemRole role) {
        return whitelistMapper.findActiveWithSystemRoles().stream()
                .filter(record -> systemRoles(record.getRoles()).contains(role.code()))
                .map(ReviewerWhitelistRecord::getEmployeeNo)
                .toList();
    }

    public List<ReviewRole> rolesForEmployee(String employeeNo) {
        return rolesByEmployee(List.of(employeeNo)).getOrDefault(employeeNo, List.of());
    }

    public static List<ReviewRole> supportedRoles() {
        return SUPPORTED_ROLE_ORDER;
    }

    /** 暂不校验人员和角色是否属于白名单；已有人员资料仍用于返回展示信息。 */
    public List<WhitelistPersonView> findPeopleByEmployeeNos(List<String> employeeNos) {
        if (employeeNos == null || employeeNos.isEmpty()) {
            return List.of();
        }
        return employeeNos.stream().distinct().map(employeeNo -> {
            ReviewerWhitelistRecord record = whitelistMapper.findActiveByEmployeeNo(employeeNo);
            return record == null ? new WhitelistPersonView(employeeNo, null, null, null, null)
                    : WhitelistPersonView.from(record);
        }).toList();
    }

    /**
     * 用户中心成功返回至少一项资料或 PCB 系统角色时才覆盖已有缓存，避免临时网络故障清空已保存的邮箱、手机号等数据。
     */
    private boolean fillProfile(ReviewerWhitelistRecord record) {
        UserCenterUserProfileClient.UserProfile profile = userProfileClient.getByEmployeeNo(record.getEmployeeNo());
        boolean profileAvailable = !record.getEmployeeNo().equals(profile.displayName())
                || profile.email() != null || profile.mobile() != null || profile.deptName() != null || !profile.roles().isEmpty();
        if (!profileAvailable) {
            if (record.getId() == null) {
                record.setDisplayName(record.getEmployeeNo());
            }
            return false;
        }
        record.setDisplayName(profile.displayName());
        record.setEmail(profile.email());
        record.setMobile(profile.mobile());
        record.setDepartmentName(profile.deptName());
        record.setRoles(String.join(",", profile.roles()));
        return true;
    }

    private ReviewerWhitelistView toView(ReviewerWhitelistRecord record, List<ReviewRole> roles) {
        return new ReviewerWhitelistView(record.getId(), List.copyOf(roles), record.getEmployeeNo(),
                record.getDisplayName(), record.getEmail(), record.getMobile(), record.getDepartmentName(), systemRoles(record.getRoles()), record.getCreatedAt());
    }

    private List<String> systemRoles(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .filter(role -> role != null && !role.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private int normalizePageNum(Integer pageNum) {
        if (pageNum != null && pageNum < 1) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "白名单页码必须从 1 开始");
        }
        return pageNum == null ? 1 : pageNum;
    }

    private int normalizePageSize(Integer pageSize) {
        if (pageSize != null && (pageSize < 1 || pageSize > 1000)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "白名单每页条数必须在 1 到 1000 之间");
        }
        return pageSize == null ? 20 : pageSize;
    }

    public record RoleEmployeeNos(ReviewRole reviewRole, List<String> employeeNos) { }
    public record RoleEmployeeNosView(ReviewRole reviewRole, List<String> employeeNos) { }
    public record ReviewerWhitelistView(Long id, List<ReviewRole> reviewRoles, String employeeNo, String displayName,
                                        String email, String mobile, String deptName, List<String> roles,
                                        java.time.LocalDateTime createdAt) {
    }
    public record ReviewerWhitelistQuery(String keyword, Integer pageNum, Integer pageSize) { }
    /** 分页响应字段与前端约定为 pageNum、pageSize、total。 */
    public record ReviewerWhitelistListPage(long total, int pageNum, int pageSize, List<ReviewerWhitelistListItem> items) { }
    public record ReviewerWhitelistListItem(Long id, List<ReviewRoleView> reviewRoles, String employeeNo, String displayName,
                                            String email, String mobile, String deptName, List<String> roles, LocalDateTime createdAt) { }
    public record ReviewRoleView(String code, String name) { }
    public record AssignableReviewerView(String employeeNo, String displayName, String email, String mobile,
                                         String deptName, List<ReviewRole> whitelistRoles,
                                         java.time.LocalDateTime createdAt) {
        static AssignableReviewerView from(AssignableReviewerRecord record, List<ReviewRole> roles) {
            return new AssignableReviewerView(record.getEmployeeNo(), record.getDisplayName(), record.getEmail(), record.getMobile(),
                    record.getDepartmentName(), List.copyOf(roles), record.getCreatedAt());
        }
    }
    public record WhitelistPersonView(String employeeNo, String displayName, String email, String mobile,
                                      String deptName) {
        static WhitelistPersonView from(ReviewerWhitelistRecord record) {
            return new WhitelistPersonView(record.getEmployeeNo(), record.getDisplayName(), record.getEmail(),
                    record.getMobile(), record.getDepartmentName());
        }
    }
    public record ReviewerProfile(String reviewerName, String deptName, String email) {
        public ReviewerProfile(String reviewerName, String deptName) {
            this(reviewerName, deptName, null);
        }
    }
    public record SaveResult(int createdCount, List<RoleEmployeeNosView> roleEmployeeNos) { }
    public record DeleteResult(int deletedCount) { }
}
