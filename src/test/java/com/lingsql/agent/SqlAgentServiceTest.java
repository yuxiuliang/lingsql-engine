package com.lingsql.agent;

import com.lingsql.agent.knowledge.KnowledgeContextService;
import com.lingsql.agent.memory.AgentMemoryService;
import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.prompt.SqlPromptTemplate;
import com.lingsql.chat.service.ChatMemoryService;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.DataSourceManager;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.llm.IModelGateway;
import com.lingsql.llm.ModelCallCommand;
import com.lingsql.llm.ModelCallResult;
import com.lingsql.schema.MetadataCacheService;
import com.lingsql.schema.SchemaScanner;
import com.lingsql.schema.SemanticContextVersionService;
import com.lingsql.schema.SemanticLexicon;
import com.lingsql.schema.model.TableInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SqlAgentService 单元测试：覆盖语言围栏正则清洗、重试候选表展开与显式会话记忆读取。
 *
 * @author 余炘洋
 * @date 2026-10-26
 */
class SqlAgentServiceTest {

    private IModelGateway modelGateway;
    private MetadataCacheService metadataCacheService;
    private SemanticLexicon semanticLexicon;
    private SemanticContextVersionService versionService;
    private SchemaScanner schemaScanner;
    private DataSourceManager dataSourceManager;
    private TenantDbConfigRepository configRepository;
    private ChatMemoryService chatMemoryService;
    private AgentMemoryService agentMemoryService;
    private KnowledgeContextService knowledgeContextService;
    private SqlAgentService sqlAgentService;

    @BeforeEach
    void setUp() {
        modelGateway = Mockito.mock(IModelGateway.class);
        metadataCacheService = Mockito.mock(MetadataCacheService.class);
        semanticLexicon = Mockito.mock(SemanticLexicon.class);
        versionService = Mockito.mock(SemanticContextVersionService.class);
        schemaScanner = Mockito.mock(SchemaScanner.class);
        dataSourceManager = Mockito.mock(DataSourceManager.class);
        configRepository = Mockito.mock(TenantDbConfigRepository.class);
        chatMemoryService = Mockito.mock(ChatMemoryService.class);
        agentMemoryService = Mockito.mock(AgentMemoryService.class);
        knowledgeContextService = Mockito.mock(KnowledgeContextService.class);

        sqlAgentService = new SqlAgentService(
                modelGateway,
                metadataCacheService,
                new SqlPromptTemplate(),
                semanticLexicon,
                versionService,
                schemaScanner,
                dataSourceManager,
                configRepository,
                new LingSqlProperties(),
                chatMemoryService,
                agentMemoryService,
                knowledgeContextService
        );

        TenantDbConfig config = new TenantDbConfig();
        config.setTenantId("t1");
        when(configRepository.findByTenantId("t1")).thenReturn(Optional.of(config));
        when(semanticLexicon.renderLexicon("t1")).thenReturn("无");
        when(semanticLexicon.renderJoinRules("t1")).thenReturn("无");
        when(versionService.currentVersionId("t1")).thenReturn("v1");
        when(metadataCacheService.getAiFriendlySchema(eq("t1"), anyList(), anyList())).thenReturn("SCHEMA");
        when(chatMemoryService.getHistoryPrompt("t1", 7L, "conv-1")).thenReturn("User: 上轮提问");
        when(agentMemoryService.buildPromptContext("t1", 7L)).thenReturn("");
        when(knowledgeContextService.buildContext(any(), any())).thenReturn("无");
    }

    @Test
    void generateSqlShouldStripCaseInsensitiveMysqlMarkdownFenceAndUseExplicitChatMemory() {
        when(metadataCacheService.getCachedSchema("t1")).thenReturn(List.of(table("orders")));
        when(modelGateway.chat(any(ModelCallCommand.class)))
                .thenReturn(modelResult("```MySQL\nSELECT id FROM orders LIMIT 100\n```"));

        AgentExecutionContext context = new AgentExecutionContext("exec-1", "req-1", "t1", 7L, "conv-1");
        ModelCallResult result = sqlAgentService.generateSql(context, "查订单", 1);

        assertEquals("SELECT id FROM orders LIMIT 100", result.content());
        verify(chatMemoryService).getHistoryPrompt("t1", 7L, "conv-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void generateSqlWithRetryShouldIncludeReasonCandidateTablesInSchemaSelection() {
        List<TableInfo> manyTables = new ArrayList<>();
        for (int i = 1; i <= 35; i++) {
            manyTables.add(table("unrelated_tbl_" + i));
        }
        manyTables.add(table("billing_invoice_detail"));
        when(metadataCacheService.getCachedSchema("t1")).thenReturn(manyTables);
        when(modelGateway.chat(any(ModelCallCommand.class)))
                .thenReturn(modelResult("```SQL\nSELECT id FROM billing_invoice_detail LIMIT 100\n```"));

        AgentExecutionContext context = new AgentExecutionContext("exec-1", "req-1", "t1", 7L, "conv-1");
        ModelCallResult result = sqlAgentService.generateSqlWithRetry(
                context, "统计开票数据", "Schema 回查：相近候选：billing_invoice_detail", 2);

        assertEquals("SELECT id FROM billing_invoice_detail LIMIT 100", result.content());
        ArgumentCaptor<List<TableInfo>> fullTablesCaptor = ArgumentCaptor.forClass(List.class);
        verify(metadataCacheService).getAiFriendlySchema(eq("t1"), fullTablesCaptor.capture(), anyList());
        assertTrue(fullTablesCaptor.getValue().stream()
                .anyMatch(t -> "billing_invoice_detail".equals(t.getTableName())));
    }

    private TableInfo table(String name) {
        TableInfo table = new TableInfo();
        table.setTableName(name);
        TableInfo.ColumnInfo id = new TableInfo.ColumnInfo();
        id.setColumnName("id");
        table.setColumns(List.of(id));
        return table;
    }

    private ModelCallResult modelResult(String content) {
        return new ModelCallResult(content, "p", "m", "v1", 10, 10L, "inv-1", "bv1", 1);
    }
}
