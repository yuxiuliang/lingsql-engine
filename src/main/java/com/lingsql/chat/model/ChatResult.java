package com.lingsql.chat.model;

import com.lingsql.agent.orchestration.AgentFailureCode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 问答接口响应实体。
 *
 * @author 余炘洋
 * @date 2026-01-22
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChatResult {

    /**
     * 自然语言答复。
     *
     * @author 余炘洋
     * @date 2026-01-22
     */
    private String answer;

    /**
     * 原始数据结果。
     *
     * @author 余炘洋
     * @date 2026-01-22
     */
    private List<Map<String, Object>> data;

    /**
     * 实际执行的 SQL。
     *
     * @author 余炘洋
     * @date 2026-01-22
     */
    private String sql;

    /**
     * 历史记录ID。
     *
     * @author 余炘洋
     * @date 2026-01-23
     */
    private Long historyId;

    /**
     * 执行轨迹。
     *
     * @author 余炘洋
     * @date 2026-04-07
     */
    private List<ChatTraceStep> trace;

    /**
     * 当前对话会话标识。
     *
     * @author 余炘洋
     * @date 2026-04-10
     */
    private String conversationId;

    /**
     * 结构化失败分类，成功时为空。
     *
     * @author 余炘洋
     * @date 2026-08-15
     */
    private AgentFailureCode failureCode;

    /**
     * 受控编排执行标识（可用于人工审批追踪）。
     */
    private String executionId;

    /**
     * 公开运行状态（COMPLETED / DEGRADED / AWAITING_APPROVAL / FAILED）。
     */
    private String runStatus;

    /**
     * 服务端受控图表配置（由 chart_mapper 插件生成，未授权或不可绘图时为空）。
     */
    private Map<String, Object> chartOption;

    /**
     * 兼容构造：不含扩展执行态与服务端图表配置。
     */
    public ChatResult(
            String answer,
            List<Map<String, Object>> data,
            String sql,
            Long historyId,
            List<ChatTraceStep> trace,
            String conversationId,
            AgentFailureCode failureCode
    ) {
        this(answer, data, sql, historyId, trace, conversationId, failureCode, null, null, null);
    }
}
