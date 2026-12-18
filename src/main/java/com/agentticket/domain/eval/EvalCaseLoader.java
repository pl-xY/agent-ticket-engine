package com.agentticket.domain.eval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 从 classpath:eval/cases.jsonl 加载评测用例。
 *
 * <p>用 JSONL 而不是一个巨大的 JSON 数组：一行一条，diff 友好，
 * 加用例不需要动其他行。
 */
public final class EvalCaseLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String RESOURCE = "/eval/cases.jsonl";

    private EvalCaseLoader() {
    }

    public static List<EvalCase> load() {
        try (InputStream in = EvalCaseLoader.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + RESOURCE);
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            return reader.lines()
                    .filter(line -> !line.isBlank())
                    .map(EvalCaseLoader::parse)
                    .toList();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load eval cases", e);
        }
    }

    private static EvalCase parse(String line) {
        try {
            return MAPPER.readValue(line, EvalCase.class);
        } catch (Exception e) {
            throw new IllegalStateException("Bad eval case line: " + line, e);
        }
    }
}