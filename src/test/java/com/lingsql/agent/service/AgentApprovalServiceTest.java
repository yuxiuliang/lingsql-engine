package com.lingsql.agent.service;

import com.lingsql.agent.entity.AgentApprovalNode;
import com.lingsql.agent.entity.AgentCheckpoint;
import com.lingsql.agent.model.AgentApprovalView;
import com.lingsql.agent.orchestration.AgentRunStage;
import com.lingsql.agent.repository.AgentApprovalNodeRepository;
import com.lingsql.agent.repository.AgentCheckpointRepository;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 人工审批服务规则测试。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
class AgentApprovalServiceTest {

    private final AgentApprovalNodeRepository repository = Mockito.mock(AgentApprovalNodeRepository.class);
    private final AgentApprovalService service = new AgentApprovalService(repository);

    @Test
    void requestApprovalShouldPersistPendingNode() {
        when(repository.save(any(AgentApprovalNode.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AgentApprovalNode node = service.requestApproval("tenant-a", "exec-1", AgentRunStage.APPROVAL_REQUESTED);

        assertEquals("tenant-a", node.getTenantId());
        assertEquals("exec-1", node.getExecutionId());
        assertEquals("APPROVAL_REQUESTED", node.getStage());
        assertEquals(AgentApprovalService.STATUS_PENDING, node.getStatus());
        assertEquals(null, node.getApproverId());
    }

    @Test
    void requestApprovalShouldRejectNonApprovalStage() {
        BizException exception = assertThrows(BizException.class,
                () -> service.requestApproval("tenant-a", "exec-1", AgentRunStage.SECURE_QUERY));

        assertEquals(ErrorCode.INVALID_PARAM, exception.getErrorCode());
        verify(repository, never()).save(any(AgentApprovalNode.class));
    }

    @Test
    void requestApprovalShouldRejectBlankExecutionId() {
        BizException exception = assertThrows(BizException.class,
                () -> service.requestApproval("tenant-a", "  ", AgentRunStage.APPROVAL_REQUESTED));

        assertEquals(ErrorCode.INVALID_PARAM, exception.getErrorCode());
    }

    @Test
    void decideShouldApprovePendingNode() {
        AgentApprovalNode node = node(AgentApprovalService.STATUS_PENDING);
        when(repository.findById(1L)).thenReturn(Optional.of(node));
        when(repository.decideIfPending(eq(1L), eq(AgentApprovalService.STATUS_PENDING),
                eq(AgentApprovalService.STATUS_APPROVED), eq("99"), any(LocalDateTime.class), eq("同意执行")))
                .thenReturn(1);

        AgentApprovalNode decided = service.decide(1L, true, " 99 ", "同意执行");

        assertEquals(AgentApprovalService.STATUS_APPROVED, decided.getStatus());
        assertEquals("99", decided.getApproverId());
        assertEquals("同意执行", decided.getComment());
        assertEquals(true, decided.getDecidedAt() != null);
    }

    @Test
    void decideShouldRejectConcurrentConflictWhenAtomicUpdateReturnsZero() {
        AgentApprovalNode node = node(AgentApprovalService.STATUS_PENDING);
        when(repository.findById(1L)).thenReturn(Optional.of(node));
        when(repository.decideIfPending(eq(1L), eq(AgentApprovalService.STATUS_PENDING),
                eq(AgentApprovalService.STATUS_APPROVED), eq("99"), any(LocalDateTime.class), eq("同意")))
                .thenReturn(0);

        BizException exception = assertThrows(BizException.class,
                () -> service.decide(1L, true, "99", "同意"));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
    }

    @Test
    void claimForResumeShouldSucceedOnceAndRejectConcurrentClaim() {
        AgentApprovalNode approved = node(AgentApprovalService.STATUS_APPROVED);
        when(repository.claimForResume(1L, "tenant-a", AgentApprovalService.STATUS_APPROVED,
                AgentRunStage.APPROVAL_REQUESTED.name(), AgentRunStage.RESUME_COMPLETED.name()))
                .thenReturn(1, 0);

        service.claimForResume(approved);

        BizException conflict = assertThrows(BizException.class, () -> service.claimForResume(approved));
        assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());
    }

    @Test
    void toViewsShouldEnrichSanitizedQuestionSummaryAndResumedMetadata() {
        AgentCheckpointRepository checkpointRepo = Mockito.mock(AgentCheckpointRepository.class);
        AgentApprovalService enrichedService = new AgentApprovalService(repository, checkpointRepo, new ObjectMapper());
        AgentApprovalNode approved = node(AgentApprovalService.STATUS_APPROVED);
        approved.setStage(AgentRunStage.RESUME_COMPLETED.name());

        AgentCheckpoint requestCp = new AgentCheckpoint();
        requestCp.setId(10L);
        requestCp.setTenantId("tenant-a");
        requestCp.setExecutionId("exec-1");
        requestCp.setStage(AgentRunStage.APPROVAL_REQUESTED.name());
        requestCp.setPayloadJson("{\"question\":\"查询客户 13812345678 token=abc123 " + "销售额".repeat(50) + "\"}");
        requestCp.setCreatedAt(LocalDateTime.of(2026, 10, 26, 10, 0));

        AgentCheckpoint resumedCp = new AgentCheckpoint();
        resumedCp.setId(15L);
        resumedCp.setTenantId("tenant-a");
        resumedCp.setExecutionId("exec-1");
        resumedCp.setStage(AgentRunStage.RESUME_COMPLETED.name());
        resumedCp.setCreatedAt(LocalDateTime.of(2026, 10, 26, 10, 5));

        when(checkpointRepo.findByExecutionIdInOrderByIdDesc(Set.of("exec-1")))
                .thenReturn(List.of(resumedCp, requestCp));

        List<AgentApprovalView> views = enrichedService.toViews(List.of(approved));

        assertEquals(1, views.size());
        AgentApprovalView view = views.getFirst();
        assertTrue(view.resumed());
        assertEquals(LocalDateTime.of(2026, 10, 26, 10, 5), view.resumedAt());
        assertNotNull(view.questionSummary());
        assertTrue(view.questionSummary().length() <= 120);
        assertFalse(view.questionSummary().contains("13812345678"));
        assertFalse(view.questionSummary().contains("abc123"));
    }

    @Test
    void decideShouldRejectAlreadyDecidedNode() {
        AgentApprovalNode node = node(AgentApprovalService.STATUS_APPROVED);
        when(repository.findById(1L)).thenReturn(Optional.of(node));

        BizException exception = assertThrows(BizException.class,
                () -> service.decide(1L, false, "99", "驳回"));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        verify(repository, never()).save(any(AgentApprovalNode.class));
    }

    @Test
    void decideShouldRejectMissingNode() {
        when(repository.findById(404L)).thenReturn(Optional.empty());

        BizException exception = assertThrows(BizException.class,
                () -> service.decide(404L, true, "99", null));

        assertEquals(ErrorCode.NOT_FOUND, exception.getErrorCode());
    }

    @Test
    void decideShouldRejectBlankApprover() {
        BizException exception = assertThrows(BizException.class,
                () -> service.decide(1L, true, "   ", null));

        assertEquals(ErrorCode.INVALID_PARAM, exception.getErrorCode());
        verify(repository, never()).findById(any());
    }

    @Test
    void decideShouldRejectOverlongComment() {
        BizException exception = assertThrows(BizException.class,
                () -> service.decide(1L, true, "99", "x".repeat(513)));

        assertEquals(ErrorCode.INVALID_PARAM, exception.getErrorCode());
    }

    @Test
    void listShouldRejectUnknownStatus() {
        BizException exception = assertThrows(BizException.class, () -> service.list("tenant-a", "DONE"));

        assertEquals(ErrorCode.INVALID_PARAM, exception.getErrorCode());
    }

    @Test
    void listShouldQueryByTenantAndStatus() {
        AgentApprovalNode node = node(AgentApprovalService.STATUS_PENDING);
        when(repository.findTop100ByTenantIdAndStatusOrderByCreatedAtDesc("tenant-a", AgentApprovalService.STATUS_PENDING))
                .thenReturn(List.of(node));

        List<AgentApprovalNode> nodes = service.list("tenant-a", "pending");

        assertEquals(1, nodes.size());
        verify(repository).findTop100ByTenantIdAndStatusOrderByCreatedAtDesc("tenant-a", AgentApprovalService.STATUS_PENDING);
    }

    @Test
    void listShouldQueryAllWhenNoCondition() {
        when(repository.findTop100ByOrderByCreatedAtDesc()).thenReturn(List.of(node(AgentApprovalService.STATUS_REJECTED)));

        List<AgentApprovalNode> nodes = service.list(null, null);

        assertEquals(1, nodes.size());
        verify(repository).findTop100ByOrderByCreatedAtDesc();
    }

    @Test
    void latestShouldDelegateToRepository() {
        when(repository.findTopByTenantIdAndExecutionIdOrderByIdDesc(eq("tenant-a"), eq("exec-1")))
                .thenReturn(Optional.of(node(AgentApprovalService.STATUS_PENDING)));

        assertEquals(true, service.latest("tenant-a", "exec-1").isPresent());
    }

    private AgentApprovalNode node(String status) {
        AgentApprovalNode node = new AgentApprovalNode();
        node.setId(1L);
        node.setTenantId("tenant-a");
        node.setExecutionId("exec-1");
        node.setStage(AgentRunStage.APPROVAL_REQUESTED.name());
        node.setStatus(status);
        node.setCreatedAt(LocalDateTime.now());
        return node;
    }
}
