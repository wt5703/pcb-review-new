package com.bms.review.application;

import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.review.infrastructure.OpinionConfirmationRecord;
import com.bms.review.infrastructure.OpinionReplyRecord;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 负责将意见持久化记录组装为接口视图。
 * <p>意见生命周期校验留在 OpinionApplicationService，展示组装和用户名称查询独立出来，避免应用服务继续膨胀。</p>
 */
public final class OpinionViewAssembler {
    private final ReviewOpinionMapper opinionMapper;
    private final UserCenterUserProfileClient userProfileClient;

    public OpinionViewAssembler(ReviewOpinionMapper opinionMapper, UserCenterUserProfileClient userProfileClient) {
        this.opinionMapper = opinionMapper;
        this.userProfileClient = userProfileClient;
    }

    public OpinionApplicationService.OpinionView toView(ReviewOpinionRecord record) {
        return toView(record, profileName(record.getRaisedByEmployeeNo()));
    }

    public OpinionApplicationService.OpinionView toView(ReviewOpinionRecord record, String raisedByName) {
        List<OpinionReplyRecord> replies = opinionMapper.findRepliesByOpinionId(record.getId());
        List<OpinionConfirmationRecord> confirmations = opinionMapper.findConfirmationsByOpinionId(record.getId());
        Map<Long, OpinionConfirmationRecord> confirmationByReplyId = (confirmations == null ? List.<OpinionConfirmationRecord>of() : confirmations).stream()
                .filter(item -> item.getReplyId() != null)
                .collect(Collectors.toMap(OpinionConfirmationRecord::getReplyId, Function.identity(),
                        (left, right) -> left.getId() >= right.getId() ? left : right));
        List<OpinionApplicationService.ReplyView> replyViews = (replies == null ? List.<OpinionReplyRecord>of() : replies).stream()
                .map(reply -> OpinionApplicationService.ReplyView.from(reply, confirmationByReplyId.get(reply.getId())))
                .toList();
        return OpinionApplicationService.OpinionView.from(record, raisedByName, replyViews);
    }

    /** 批量组装意见列表，避免每条意见分别查询回复和确认记录。 */
    public List<OpinionApplicationService.OpinionView> toViews(List<ReviewOpinionRecord> records,
                                                                Map<String, UserCenterUserProfileClient.UserProfile> profiles) {
        if (records == null || records.isEmpty()) return List.of();
        List<Long> opinionIds = records.stream().map(ReviewOpinionRecord::getId).toList();
        List<OpinionReplyRecord> replies = opinionMapper.findRepliesByOpinionIds(opinionIds);
        List<OpinionConfirmationRecord> confirmations = opinionMapper.findConfirmationsByOpinionIds(opinionIds);
        // 兼容未更新的测试替身或旧 Mapper 实现；正式环境使用批量查询结果。
        if (replies == null || confirmations == null) {
            return records.stream().map(record -> toView(record, profileName(record.getRaisedByEmployeeNo(), profiles))).toList();
        }
        Map<Long, Map<Long, OpinionConfirmationRecord>> confirmationByOpinion = confirmations.stream()
                .filter(item -> item.getReplyId() != null)
                .collect(Collectors.groupingBy(OpinionConfirmationRecord::getOpinionId,
                        Collectors.toMap(OpinionConfirmationRecord::getReplyId, Function.identity(),
                                (left, right) -> left.getId() >= right.getId() ? left : right)));
        Map<Long, List<OpinionReplyRecord>> repliesByOpinion = replies.stream()
                .collect(Collectors.groupingBy(OpinionReplyRecord::getOpinionId));
        return records.stream().map(record -> {
            Map<Long, OpinionConfirmationRecord> confirmationByReplyId = confirmationByOpinion.getOrDefault(record.getId(), Map.of());
            List<OpinionApplicationService.ReplyView> replyViews = repliesByOpinion.getOrDefault(record.getId(), List.of()).stream()
                    .map(reply -> OpinionApplicationService.ReplyView.from(reply, confirmationByReplyId.get(reply.getId())))
                    .toList();
            return OpinionApplicationService.OpinionView.from(record, profileName(record.getRaisedByEmployeeNo(), profiles), replyViews);
        }).toList();
    }

    public String profileName(String employeeNo) {
        return userProfileClient.getByEmployeeNo(employeeNo).displayName();
    }

    public String profileName(String employeeNo, Map<String, UserCenterUserProfileClient.UserProfile> profiles) {
        UserCenterUserProfileClient.UserProfile profile = profiles.get(employeeNo);
        return profile == null ? employeeNo : profile.displayName();
    }
}
