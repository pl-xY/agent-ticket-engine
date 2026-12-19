package com.agentticket.domain.agent;

import java.util.regex.Pattern;

/** 写操作需要明确的建单表达。否定、咨询和条件句优先保守处理。 */
final class TicketIntent {
    private static final Pattern CREATE = Pattern.compile(
            "^(?:请|帮我|我要|我想|直接|给我|麻烦|帮忙|需要|现在|立即|想要)*(?:报修|建单|(?:提交?|建立?|创建|新建|开|发起|登记)"
                    + "(?:一?[张个份])?[^，。！？,!?]{0,20}工单)");
    private static final Pattern UNCERTAIN = Pattern.compile(
            "不要|不想|不用|不需要|不必|暂不|别|无需|无须|禁止|取消|撤销|停止|暂缓|如果|假如|是否|如何|怎么|能否|[?？吗]"
                    + "|我的报修|报修记录|流程|教程|要求|示例|说明|查询|查看|进度|状态|已经|报修过|报修了");

    static boolean allowsCreation(String message) {
        if (message == null) return false;
        String text = message.replaceAll("\\s+", "");
        if (UNCERTAIN.matcher(text).find()) return false;
        for (String clause : text.split("[，,。！!；;]")) {
            if (!clause.contains("不") && CREATE.matcher(clause).find()) return true;
        }
        return false;
    }

    private TicketIntent() {}
}
