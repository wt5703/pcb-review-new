package com.bms.file.application;

import com.bms.file.domain.FileCategory;
import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class TaskLatestFileServiceTest {
    private static final FileCategory[] REVIEW_CATEGORIES = {FileCategory.PCB, FileCategory.HARDWARE,
            FileCategory.PROCESS, FileCategory.STRUCTURE, FileCategory.STRUCTURE_EXPERT};
    private final FileApplicationService files = mock(FileApplicationService.class);
    private final UserCenterUserProfileClient users = mock(UserCenterUserProfileClient.class);
    private final TaskLatestFileService service = new TaskLatestFileService(files, users);

    @Test
    void groupsAllLatestBatchFilesByCategoryAndResolvesNames() {
        when(files.listLatestByCategory(1L, FileCategory.PCB, "viewer"))
                .thenReturn(List.of(file(1L, FileCategory.PCB), file(2L, FileCategory.PCB)));
        when(files.listLatestByCategory(1L, FileCategory.STRUCTURE_EXPERT, "viewer"))
                .thenReturn(List.of(file(3L, FileCategory.STRUCTURE_EXPERT)));
        when(users.getByEmployeeNos(anyList())).thenReturn(Map.of("u1",
                new UserCenterUserProfileClient.UserProfile("u1", "张工", null, null, null)));
        var result = service.list(1L, "viewer");
        assertThat(result).containsOnlyKeys(REVIEW_CATEGORIES);
        assertThat(result.get(FileCategory.PCB)).extracting(TaskLatestFileService.TaskFileView::id).containsExactly(1L, 2L);
        assertThat(result.get(FileCategory.STRUCTURE_EXPERT)).extracting(TaskLatestFileService.TaskFileView::id).containsExactly(3L);
        assertThat(result.get(FileCategory.PROCESS)).isEmpty();
        assertThat(result.get(FileCategory.HARDWARE)).isEmpty();
        assertThat(result.values().stream().flatMap(List::stream).toList())
                .extracting(TaskLatestFileService.TaskFileView::uploadedByName).containsOnly("张工");
        for (FileCategory category : REVIEW_CATEGORIES) verify(files).listLatestByCategory(1L, category, "viewer");
        verify(files, never()).listLatestByCategory(1L, FileCategory.OA_SCRAP_PROCESS, "viewer");
        verify(files, never()).listLatestByCategory(1L, FileCategory.MATERIAL_RETURN_SLIP, "viewer");
    }

    @Test
    void returnsEveryCategoryWithAnEmptyListWhenNoFilesExist() {
        assertThat(service.list(1L, "viewer"))
                .containsOnlyKeys(REVIEW_CATEGORIES)
                .allSatisfy((category, categoryFiles) -> assertThat(categoryFiles).isEmpty());
    }

    @Test
    void propagatesAccessFailureBeforeLookingUpNames() {
        when(files.listLatestByCategory(1L, FileCategory.PCB, "viewer"))
                .thenThrow(new com.bms.common.BusinessException(com.bms.common.ErrorCode.FORBIDDEN, "无权访问"));
        assertThatThrownBy(() -> service.list(1L, "viewer")).hasMessage("无权访问");
        verifyNoInteractions(users);
    }

    private FileApplicationService.FileView file(long id, FileCategory category) {
        return new FileApplicationService.FileView(id, 1L, category, "设计.pdf", "pdf", 10L, null,
                "uuid-" + id, null, "u1", java.time.LocalDateTime.of(2026, 11, 16, 10, 30), "DRAFT", true, 0, null);
    }
}
