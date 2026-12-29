package com.lingsql.agent.service;

import com.lingsql.agent.entity.AgentApprovalNode;
import com.lingsql.agent.entity.AgentCheckpoint;
import com.lingsql.agent.model.AgentApprovalView;
import com.lingsql.agent.orchestration.AgentRunStage;
import com.lingsql.agent.repository.AgentApprovalNodeRepository;
import com.lingsql.agent.repository.AgentCheckpointRepository;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 人工审批服务：记录审批节点并只允许从安全阶段之前恢复。
 *
 * <p>审批节点只能由受控编排发起；裁决与续跑均通过数据库原子条件更新保证并发安全：
 * 同一节点只能裁决一次、同一执行只能续跑一次。</p>
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
@Service
public class AgentApprovalService {

    /** 待审批。 */
    public static final String STATUS_PENDING = "PENDING";
    /** 审批通过。 */
    public static final String STATUS_APPROVED = "APPROVED";
    /** 审批驳回。 */
    public static final String STATUS_REJECTED = "REJECTED";

    private static final int MAX_COMMENT_LENGTH = 512;
    private static final int MAX_QUESTION_SUMMARY_LENGTH = 120;
    private static final List<String> KNOWN_STATUS = List.of(STATUS_PENDING, STATUS_APPROVED, STATUS_REJECTED);

    /** 审批摘要脱敏正则：避免把手机号、证件号、明显凭据字段直出工作台列表。 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("\\b1[3-9]\\d{9}\\b");
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("\\b\\d{17}[0-9Xx]\\b");
    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|api[-_]?key|access[-_]?key|密码|密钥|令牌)\\s*[:=：]\\s*\\S+");

    private final AgentApprovalNodeRepository repository;
    private final AgentCheckpointRepository checkpointRepository;
    private final ObjectMapper objectMapper;

    /**
     * 兼容构造：仅注入审批节点仓储（用于轻量单测）。
     *
     * @param repository 审批节点仓储
     */
    public AgentApprovalService(AgentApprovalNodeRepository repository) {
        this(repository, null, new ObjectMapper());
    }

    /**
     * 完整构造：注入审批节点仓储、检查点仓储与 JSON 解析器。
     *
     * @param repository           审批节点仓储
     * @param checkpointRepository 检查点仓储
     * @param objectMapper         JSON 编解码器
     */
    @Autowired
    public AgentApprovalService(AgentApprovalNodeRepository repository,
                                AgentCheckpointRepository checkpointRepository,
                                ObjectMapper objectMapper) {
        this.repository = repository;
        this.checkpointRepository = checkpointRepository;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    /**
     * 发起人工审批节点。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @param stage       恢复点阶段
     * @return 审批节点
     * @author 余炘洋
     * @date 2026-10-17
     */
    public AgentApprovalNode requestApproval(String tenantId, String executionId, AgentRunStage stage) {
        if (!StringUtils.hasText(tenantId) || !StringUtils.hasText(executionId)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "审批节点缺少租户或执行标识");
        }
        if (stage == null || !stage.isApprovalStage()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "人工审批只能挂在受控审批阶段");
        }
        AgentApprovalNode node = new AgentApprovalNode();
        node.setTenantId(tenantId.trim());
        node.setExecutionId(executionId.trim());
        node.setStage(stage.name());
        node.setStatus(STATUS_PENDING);
        node.setCreatedAt(LocalDateTime.now());
        return repository.save(node);
    }

    /**
     * 按主键读取审批节点。
     *
     * @param id 审批节点主键
     * @return 审批节点
     * @author 余炘洋
     * @date 2026-10-17
     */
    public AgentApprovalNode require(Long id) {
        if (id == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "审批节点标识不能为空");
        }
        return repository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "审批节点不存在"));
    }

    /**
     * 审批决策：通过数据库原子条件更新保证只允许对 {@code PENDING} 节点裁决一次。
     *
     * @param id         审批节点主键
     * @param approved   是否通过
     * @param approverId 审批人标识
     * @param comment    审批意见
     * @return 裁决后的审批节点
     * @author 余炘洋
     * @date 2026-10-17
     */
    @Transactional
    public AgentApprovalNode decide(Long id, boolean approved, String approverId, String comment) {
        if (!StringUtils.hasText(approverId)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "审批人不能为空");
        }
        if (comment != null && comment.length() > MAX_COMMENT_LENGTH) {
            throw new BizException(ErrorCode.INVALID_PARAM, "审批意见不能超过512个字符");
        }
        AgentApprovalNode node = require(id);
        if (!STATUS_PENDING.equals(node.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "审批节点已裁决，不可重复决策");
        }
        String targetStatus = approved ? STATUS_APPROVED : STATUS_REJECTED;
        String normalizedApprover = approverId.trim();
        LocalDateTime decidedAt = LocalDateTime.now();
        int updated = repository.decideIfPending(
                node.getId(), STATUS_PENDING, targetStatus, normalizedApprover, decidedAt, comment);
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "审批节点已裁决，不可重复决策");
        }
        node.setStatus(targetStatus);
        node.setApproverId(normalizedApprover);
        node.setDecidedAt(decidedAt);
        node.setComment(comment);
        return node;
    }

    /**
     * 原子抢占续跑执行权：仅当节点处于 {@code APPROVED} 且仍停留在 {@code APPROVAL_REQUESTED}
     * 阶段时推进为 {@code RESUME_COMPLETED}，独立提交以在模型调用前立即阻断并发重复续跑。
     *
     * @param node 已审批通过的节点
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void claimForResume(AgentApprovalNode node) {
        if (node == null || node.getId() == null) {
            throw new BizException(ErrorCode.CONFLICT, "该执行没有人工审批节点，禁止恢复");
        }
        if (!STATUS_APPROVED.equals(node.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "人工审批未通过，禁止续跑");
        }
        if (!AgentRunStage.APPROVAL_REQUESTED.name().equals(node.getStage())) {
            throw new BizException(ErrorCode.CONFLICT, "该审批节点已发起续跑，禁止重复执行");
        }
        int updated = repository.claimForResume(
                node.getId(),
                node.getTenantId(),
                STATUS_APPROVED,
                AgentRunStage.APPROVAL_REQUESTED.name(),
                AgentRunStage.RESUME_COMPLETED.name()
        );
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "该审批节点已发起续跑，禁止重复执行");
        }
    }

    /**
     * 最新审批节点（按主键倒序）。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @return 最新审批节点
     * @author 余炘洋
     * @date 2026-10-05
     */
    public Optional<AgentApprovalNode> latest(String tenantId, String executionId) {
        return repository.findTopByTenantIdAndExecutionIdOrderByIdDesc(tenantId, executionId);
    }

    /**
     * 审批节点列表：最多返回 100 条，按创建时间倒序。
     *
     * @param tenantId 租户标识，为空时查询全部（仅系统管理员可调用）
     * @param status   审批状态，为空时查询全部
     * @return 审批节点列表
     * @author 余炘洋
     * @date 2026-10-17
     */
    public List<AgentApprovalNode> list(String tenantId, String status) {
        String safeStatus = null;
        if (StringUtils.hasText(status)) {
            safeStatus = status.trim().toUpperCase();
            if (!KNOWN_STATUS.contains(safeStatus)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "审批状态取值非法");
            }
        }
        boolean hasTenant = StringUtils.hasText(tenantId);
        String safeTenantId = hasTenant ? tenantId.trim() : null;
        if (hasTenant && safeStatus != null) {
            return repository.findTop100ByTenantIdAndStatusOrderByCreatedAtDesc(safeTenantId, safeStatus);
        }
        if (hasTenant) {
            return repository.findTop100ByTenantIdOrderByCreatedAtDesc(safeTenantId);
        }
        if (safeStatus != null) {
            return repository.findTop100ByStatusOrderByCreatedAtDesc(safeStatus);
        }
        return repository.findTop100ByOrderByCreatedAtDesc();
    }

    /**
     * 批量将审批节点装配为面向工作台的视图，附带脱敏提问摘要与续跑状态。
     *
     * @param nodes 审批节点列表
     * @return 视图列表
     */
    public List<AgentApprovalView> toViews(List<AgentApprovalNode> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return List.of();
        }
        Map<String, String> questionByExecution = new HashMap<>();
        Map<String, LocalDateTime> resumedAtByExecution = new HashMap<>();
        if (checkpointRepository != null) {
            Set<String> executionIds = nodes.stream()
                    .map(AgentApprovalNode::getExecutionId)
                    .filter(StringUtils::hasText)
                    .collect(Collectors.toSet());
            if (!executionIds.isEmpty()) {
                List<AgentCheckpoint> checkpoints = checkpointRepository.findByExecutionIdInOrderByIdDesc(executionIds);
                for (AgentCheckpoint checkpoint : checkpoints) {
                    if (checkpoint == null || !StringUtils.hasText(checkpoint.getExecutionId())) {
                        continue;
                    }
                    String key = executionKey(checkpoint.getTenantId(), checkpoint.getExecutionId());
                    if (AgentRunStage.APPROVAL_REQUESTED.name().equals(checkpoint.getStage())
                            && !questionByExecution.containsKey(key)) {
                        String summary = extractQuestionSummary(checkpoint.getPayloadJson());
                        if (summary != null) {
                            questionByExecution.put(key, summary);
                        }
                    }
                    if (AgentRunStage.RESUME_COMPLETED.name().equals(checkpoint.getStage())
                            && !resumedAtByExecution.containsKey(key)) {
                        resumedAtByExecution.put(key, checkpoint.getCreatedAt());
                    }
                }
            }
        }
        return nodes.stream()
                .map(node -> buildView(node, questionByExecution, resumedAtByExecution))
                .toList();
    }

    /**
     * 将单个审批节点装配为视图。
     *
     * @param node 审批节点
     * @return 审批节点视图
     */
    public AgentApprovalView toView(AgentApprovalNode node) {
        if (node == null) {
            return null;
        }
        return toViews(List.of(node)).getFirst();
    }

    private AgentApprovalView buildView(AgentApprovalNode node,
                                        Map<String, String> questionByExecution,
                                        Map<String, LocalDateTime> resumedAtByExecution) {
        String key = executionKey(node.getTenantId(), node.getExecutionId());
        LocalDateTime resumedAt = resumedAtByExecution.get(key);
        boolean resumed = AgentRunStage.RESUME_COMPLETED.name().equals(node.getStage()) || resumedAt != null;
        return new AgentApprovalView(
                node.getId(),
                node.getTenantId(),
                node.getExecutionId(),
                node.getStage(),
                node.getStatus(),
                node.getApproverId(),
                node.getComment(),
                node.getCreatedAt(),
                node.getDecidedAt(),
                questionByExecution.get(key),
                resumed,
                resumedAt
        );
    }

    private String executionKey(String tenantId, String executionId) {
        return (tenantId == null ? "" : tenantId) + "|" + (executionId == null ? "" : executionId);
    }

    /**
     * 从审批检查点载荷中提取用户提问并做脱敏与截断（最多 120 字符）。
     *
     * @param payloadJson 检查点载荷 JSON
     * @return 脱敏摘要；无法解析时返回 null
     */
    private String extractQuestionSummary(String payloadJson) {
        if (!StringUtils.hasText(payloadJson)) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(payloadJson);
            String question = root == null ? null : root.path("question").asString(null);
            if (!StringUtils.hasText(question)) {
                return null;
            }
            return sanitizeQuestionSummary(question);
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 脱敏并截断提问摘要至 120 字符。
     *
     * @param rawQuestion 原始提问
     * @return 脱敏摘要
     */
    static String sanitizeQuestionSummary(String rawQuestion) {
        if (!StringUtils.hasText(rawQuestion)) {
            return null;
        }
        String sanitized = rawQuestion.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        sanitized = SECRET_KV_PATTERN.matcher(sanitized).replaceAll("$1=***");
        sanitized = ID_CARD_PATTERN.matcher(sanitized).replaceAll("******************");
        sanitized = PHONE_PATTERN.matcher(sanitized).replaceAll("***********");
        if (sanitized.length() <= MAX_QUESTION_SUMMARY_LENGTH) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_QUESTION_SUMMARY_LENGTH - 1) + "…";
    }
}
