package com.bms.review.application;

import com.bms.identity.infrastructure.UserCenterDictionaryClient;

import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.ReviewerWhitelistMapper;
import com.bms.review.infrastructure.ReviewerWhitelistRecord;
import com.bms.review.infrastructure.AssignableReviewerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author 王涛
 * @date 2026-09-22
 * @description 验证白名单按评审角色和员工工号一对多保存，且单次请求可以同时处理五类允许的评审角色。
 */
class ReviewerWhitelistApplicationServiceTest {
    private final ReviewerWhitelistMapper whitelistMapper = mock(ReviewerWhitelistMapper.class);
    private final UserCenterUserProfileClient userProfileClient = mock(UserCenterUserProfileClient.class);
    private final UserCenterDictionaryClient dictionaryClient = mock(UserCenterDictionaryClient.class);
    private final ReviewerWhitelistApplicationService service = new ReviewerWhitelistApplicationService(whitelistMapper, userProfileClient, dictionaryClient);

    @BeforeEach
    void mockUserCenter() {
        when(userProfileClient.getByEmployeeNo(any())).thenAnswer(invocation -> {
            String number = invocation.getArgument(0);
            return new UserCenterUserProfileClient.UserProfile(number, number, null, null, null);
        });
    }

    @Test
    void shouldAddEmployeeNumbersForSupportedReviewRoles() {
        when(whitelistMapper.findAll()).thenReturn(List.of());
        ReviewerWhitelistApplicationService.SaveResult result = service.add(List.of(
                        new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.HARDWARE, List.of("HW-1001", "HW-1002")),
                        new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.EMC, List.of("EMC-1001")),
                        new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.STRUCTURE, List.of("STR-1001")),
                        new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.PROCESS, List.of("PRO-1001")),
                        new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.PCB, List.of("PCB-1001"))),
                "BMS001");

        assertThat(result.createdCount()).isEqualTo(6);
        verify(whitelistMapper, times(6)).insert(any());
        verify(whitelistMapper, times(6)).addOrRestoreRole(any(), any(), any());
    }

    @Test
    void shouldPersistPcbSystemRolesWhenAddingWhitelistPerson() {
        when(userProfileClient.getByEmployeeNo("BMS002")).thenReturn(
                new UserCenterUserProfileClient.UserProfile("BMS002", "张三", "zhangsan@leapmotor.com", null, "BMS硬件开发部",
                        List.of("PCB-LEADER", "PLAIN-USER", "ADMIN")));
        when(whitelistMapper.findAll()).thenReturn(List.of());

        service.add(List.of(new ReviewerWhitelistApplicationService.RoleEmployeeNos(
                ReviewRole.EMC, List.of("BMS002"))), "BMS001");

        ArgumentCaptor<ReviewerWhitelistRecord> captor = ArgumentCaptor.forClass(ReviewerWhitelistRecord.class);
        verify(whitelistMapper).insert(captor.capture());
        assertThat(captor.getValue().getRoles()).isEqualTo("PCB-LEADER,PLAIN-USER,ADMIN");
    }

    @Test
    void shouldLogicallyDeleteEveryActiveRoleMappingForEmployeeNumber() {
        ReviewerWhitelistRecord person = person(1L, "PCB-1001", "PCB");
        when(whitelistMapper.lockByEmployeeNo("PCB-1001")).thenReturn(person);
        when(whitelistMapper.logicDeleteById(1L, "BMS001")).thenReturn(1);

        ReviewerWhitelistApplicationService.DeleteResult result = service.remove(null, "PCB-1001", "BMS001");

        assertThat(result.deletedCount()).isEqualTo(1);
        verify(whitelistMapper).logicDeleteRolesByEmployeeNo("PCB-1001", "BMS001");
    }

    @Test
    void shouldKeepOnePersonWhenAddingDifferentRoles() {
        ReviewerWhitelistRecord existingPerson = person(1L, "BMS002", null);
        when(whitelistMapper.lockByEmployeeNo("BMS002")).thenReturn(null, existingPerson);
        when(whitelistMapper.findAll()).thenReturn(List.of());
        var result = service.add(List.of(
                new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.HARDWARE, List.of("BMS002")),
                new ReviewerWhitelistApplicationService.RoleEmployeeNos(ReviewRole.EMC, List.of("BMS002"))),
                "BMS001");
        assertThat(result.createdCount()).isEqualTo(2);
        verify(whitelistMapper, times(1)).insert(any());
        verify(whitelistMapper).addOrRestoreRole("BMS002", "HARDWARE", "BMS001");
        verify(whitelistMapper).addOrRestoreRole("BMS002", "EMC", "BMS001");
    }

    @Test
    void shouldKeepPersonWhenRemovingOneOfMultipleRoles() {
        when(whitelistMapper.lockActiveById(1L)).thenReturn(person(1L, "BMS002", null));
        when(whitelistMapper.logicDeleteRole("BMS002", "EMC", "BMS001")).thenReturn(1);
        when(whitelistMapper.countActiveRoles("BMS002")).thenReturn(1L);
        service.removeRole(1L, ReviewRole.EMC, "BMS001");
        verify(whitelistMapper, times(0)).logicDeleteById(anyLong(), any());
    }

    @Test
    void shouldDisablePersonWhenRemovingLastRole() {
        when(whitelistMapper.lockActiveById(1L)).thenReturn(person(1L, "BMS002", null));
        when(whitelistMapper.logicDeleteRole("BMS002", "EMC", "BMS001")).thenReturn(1);
        when(whitelistMapper.countActiveRoles("BMS002")).thenReturn(0L);
        service.removeRole(1L, ReviewRole.EMC, "BMS001");
        verify(whitelistMapper).logicDeleteById(1L, "BMS001");
    }

    @Test
    void shouldPagePeopleAndIncludeAllRoles() {
        ReviewerWhitelistRecord hardware = person(1L, "BMS002", "HARDWARE");
        hardware.setRoles("PCB-LEADER,PLAIN-USER");
        ReviewerWhitelistRecord emc = person(1L, "BMS002", "EMC");
        when(whitelistMapper.countByKeyword("")).thenReturn(2L);
        when(whitelistMapper.findPageByKeyword("", 0, 1)).thenReturn(List.of(hardware));
        when(whitelistMapper.findRolesByEmployeeNos(List.of("BMS002"))).thenReturn(List.of(hardware, emc));
        when(dictionaryClient.findName(UserCenterDictionaryClient.REVIEW_ROLE, "EMC")).thenReturn("电磁兼容评审");
        var page = service.listPage(new ReviewerWhitelistApplicationService.ReviewerWhitelistQuery(null, 1, 1));
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).reviewRoles()).containsExactlyInAnyOrder(
                new ReviewerWhitelistApplicationService.ReviewRoleView("HARDWARE", ReviewRole.HARDWARE.displayName()),
                new ReviewerWhitelistApplicationService.ReviewRoleView("EMC", "电磁兼容评审"));
        assertThat(page.items().get(0).roles()).containsExactly("PCB-LEADER", "PLAIN-USER");
    }


    @Test
    void shouldDeduplicateAssignablePeopleAcrossRoles() {
        AssignableReviewerRecord first = new AssignableReviewerRecord(); first.setEmployeeNo("BMS002"); first.setWhitelistRole("HARDWARE");
        AssignableReviewerRecord second = new AssignableReviewerRecord(); second.setEmployeeNo("BMS002"); second.setWhitelistRole("EMC");
        when(whitelistMapper.findAssignableUsersByRoles(List.of("HARDWARE", "EMC"))).thenReturn(List.of(first, second));
        when(whitelistMapper.findRolesByEmployeeNos(List.of("BMS002"))).thenReturn(List.of(person(1L, "BMS002", "HARDWARE"), person(1L, "BMS002", "EMC")));
        var people = service.listAssignableUsers(List.of(ReviewRole.HARDWARE, ReviewRole.EMC));
        assertThat(people).hasSize(1);
        assertThat(people.get(0).whitelistRoles()).containsExactlyInAnyOrder(ReviewRole.HARDWARE, ReviewRole.EMC);
    }

    @Test
    void shouldAcceptEmployeeNumbersWithoutCheckingWhitelistRole() {
        ReviewerWhitelistRecord existing = person(1L, "BMS002", null);
        existing.setDisplayName("张三");
        when(whitelistMapper.findActiveByEmployeeNo("BMS002")).thenReturn(existing);

        var people = service.findPeopleByEmployeeNos(List.of("BMS002", "BMS099", "BMS099"));

        assertThat(people).extracting(ReviewerWhitelistApplicationService.WhitelistPersonView::employeeNo)
                .containsExactly("BMS002", "BMS099");
        assertThat(people.get(0).displayName()).isEqualTo("张三");
        assertThat(people.get(1).displayName()).isNull();
        verify(whitelistMapper, times(0)).findByRoleAndEmployeeNo(any(), any());
    }

    private ReviewerWhitelistRecord person(long id, String employeeNo, String role) {
        ReviewerWhitelistRecord record = new ReviewerWhitelistRecord();
        record.setId(id); record.setEmployeeNo(employeeNo); record.setReviewRole(role); record.setDisplayName(employeeNo);
        return record;
    }
}
