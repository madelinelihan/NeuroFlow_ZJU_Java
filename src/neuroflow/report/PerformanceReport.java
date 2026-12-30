package neuroflow.report;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 对应 results/sample_report.json。节点时间为毫秒时间戳，采样时间相对本轮起点。 */
public record PerformanceReport(String graphId, long totalTimeMs,
                                List<NodeExecution> executionOrder, Metrics performanceMetrics) {
    public record NodeExecution(String nodeId, long startTimeMs, long endTimeMs,
                                long durationMs, int outputSize) {}

    public record Sample(long timestampMs, int activeThreads, int finishedNodes) {}

    public record Metrics(int peakMemoryMb, int maxConcurrency, String avgThreadUtilization,
                          List<Sample> parallelismCurve) {}

    public void writeTo(Path file) throws IOException {
        Gson gson = new GsonBuilder()
                .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                .setPrettyPrinting()
                .create();
        try (Writer writer = Files.newBufferedWriter(file)) {
            gson.toJson(this, writer);
        }
    }
}
