package com.agentticket.common.exception;

/**
 * 单用户进行中的 run 数超过 app.agent.max-active-runs-per-user 限制时抛出。
 * 由全局异常处理映射为 429，提示客户端等待当前 run 结束后再提交。
 */
public class ActiveRunLimitException extends RuntimeException {

    public ActiveRunLimitException(String message) {
        super(message);
    }
}
