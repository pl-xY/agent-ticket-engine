package com.agentticket.web;

import com.agentticket.domain.eval.EvalReport;
import com.agentticket.domain.eval.EvalService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评测入口。
 *
 * <p>{@code GET /api/eval/run} 会用当前生效的 AgentDecider 跑一遍用例，
 * 并返回工具选择准确率、意图准确率和知识库命中率。
 *
 * <p>恢复成功率不在这个接口里：它需要真实的崩溃/恢复过程，见
 * {@code RecoveryEvalTest}。
 */
@RestController
@RequestMapping("/api/eval")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @GetMapping("/run")
    public EvalReport run() {
        return evalService.runAll();
    }
}