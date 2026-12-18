package com.agentticket.domain.eval;

import com.agentticket.domain.agent.AgentDecider;
import com.agentticket.domain.agent.AgentDecision;
import com.agentticket.domain.knowledge.KnowledgeChunk;
import com.agentticket.domain.knowledge.KnowledgeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 评测服务。
 *
 * <p>决策评测使用<b>当前生效的</b> AgentDecider：无 key 时评的是规则决策器，
 * 有 key 时评的是 LLM。这比"写死评某一个实现"更有意义，因为线上跑的是哪个，
 * 就应该评哪个。
 *
 * <p>知识库评测会先幂等入库一份 fixture，再对 knowledge 类用例做检索命中判断。
 * 数据库不可用时该部分自动跳过，不影响决策评测。
 */
@Service
public class EvalService {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);

    private static final String FIXTURE_TITLE = "IT 故障排查指引合集";
    private static final String FIXTURE_CONTENT = """
            网络连不上：检查 Wi-Fi 是否连接、VPN 是否登录、网线是否插好。
            VPN 登录不上：确认账号密码是否正确，重启 VPN 客户端。
            邮箱打不开：检查 Exchange 服务状态，重新配置邮箱账户。
            无法连接打印机：检查打印机电源与网络，重新添加打印机。
            公司 Wi-Fi 连接不上：忘记网络后重新连接，检查 IP 配置。
            系统访问不了：确认账号权限，清除浏览器缓存。
            蓝屏问题排查：记录错误码，检查最近安装的驱动。
            共享盘打不开：确认共享权限，尝试重新映射网络驱动器。
            OA 系统不能访问：检查 VPN 是否在线，清除缓存，换浏览器。
            网络故障：先检查 Wi-Fi 和 VPN，仍无法解决再提交工单。
            """;

    private final AgentDecider decider;
    private final KnowledgeService knowledgeService;
    private final List<EvalCase> cases;

    public EvalService(AgentDecider decider, KnowledgeService knowledgeService) {
        this.decider = decider;
        this.knowledgeService = knowledgeService;
        this.cases = EvalCaseLoader.load();
    }

    public EvalReport runAll() {
        List<EvalReport.CaseResult> details = new ArrayList<>();
        int toolCorrect = 0;
        int intentCorrect = 0;

        for (EvalCase evalCase : cases) {
            AgentDecision decision = decider.decide(evalCase.message(), List.of());
            String actualTool = decision.done() ? null : decision.tool();
            boolean toolOk = Objects.equals(evalCase.expectedTool(), actualTool);
            boolean intentOk = Objects.equals(evalCase.expectedIntent(), decision.intent());

            if (toolOk) {
                toolCorrect++;
            }
            if (intentOk) {
                intentCorrect++;
            }

            details.add(new EvalReport.CaseResult(
                    evalCase.id(), evalCase.category(), evalCase.message(),
                    evalCase.expectedTool(), actualTool, toolOk,
                    evalCase.expectedIntent(), decision.intent(), intentOk,
                    evalCase.note()));
        }

        int knowledgeTotal = 0;
        int knowledgeHits = 0;
        try {
            ensureFixture();
            for (EvalCase evalCase : cases) {
                if (!"knowledge".equals(evalCase.category())
                        || evalCase.knowledgeKeyword() == null) {
                    continue;
                }
                knowledgeTotal++;
                List<KnowledgeChunk> chunks = knowledgeService.search(evalCase.message(), 5);
                boolean hit = chunks.stream().anyMatch(chunk ->
                        chunk.content() != null
                                && chunk.content().contains(evalCase.knowledgeKeyword()));
                if (hit) {
                    knowledgeHits++;
                }
            }
        } catch (Exception e) {
            log.warn("Knowledge eval skipped: {}", e.getMessage());
            knowledgeTotal = 0;
            knowledgeHits = 0;
        }

        return new EvalReport(
                cases.size(),
                toolCorrect,
                intentCorrect,
                ratio(toolCorrect, cases.size()),
                ratio(intentCorrect, cases.size()),
                knowledgeTotal,
                knowledgeHits,
                ratio(knowledgeHits, knowledgeTotal),
                details);
    }

    private void ensureFixture() {
        knowledgeService.ingest(FIXTURE_TITLE, FIXTURE_CONTENT, "MANUAL", null, null);
    }

    private double ratio(int numerator, int denominator) {
        if (denominator <= 0) {
            return 0;
        }
        return Math.round((double) numerator / denominator * 10_000d) / 10_000d;
    }
}