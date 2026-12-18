package com.agentticket;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Agent 工单执行引擎启动类。
 *
 * <p>本项目的核心不在"能聊天"，而在"Agent 调用业务工具时，执行过程可恢复、
 * 写入不重复、操作不越权、全程可追溯"。因此 Agent 编排、状态机、幂等与恢复
 * 都是自己实现的，LangChain4j 只承担模型接入与 function calling。
 */
@EnableScheduling
@SpringBootApplication
public class AgentTicketApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentTicketApplication.class, args);
    }
}