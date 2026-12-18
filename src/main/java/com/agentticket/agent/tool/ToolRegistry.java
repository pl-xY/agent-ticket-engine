package com.agentticket.agent.tool;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Tool 注册表。启动时收集所有 {@link Tool} Bean，按 name 建立索引。
 *
 * <p>用不可变 Map 保存：运行期不允许新增/覆盖工具，避免"模型能调到未审核的工具"。
 */
@Component
public class ToolRegistry {

    private final Map<String, Tool> byName;

    public ToolRegistry(List<Tool> tools) {
        this.byName = tools.stream()
                .collect(Collectors.toUnmodifiableMap(Tool::name, Function.identity()));
    }

    public Tool get(String name) {
        Tool tool = byName.get(name);
        if (tool == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }
        return tool;
    }

    public boolean contains(String name) {
        return byName.containsKey(name);
    }

    public Collection<Tool> all() {
        return byName.values();
    }

    /** 生成给模型看的工具清单（保持稳定顺序，便于模型缓存）。 */
    public String describeAll() {
        StringBuilder sb = new StringBuilder();
        byName.keySet().stream().sorted().forEach(name -> {
            Tool tool = byName.get(name);
            sb.append("- ").append(name).append(": ").append(tool.description())
                    .append(" parameters=").append(tool.parameterSchema()).append('\n');
        });
        return sb.toString();
    }
}