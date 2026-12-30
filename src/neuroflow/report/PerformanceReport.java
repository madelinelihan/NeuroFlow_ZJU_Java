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
public record PerformanceReport(String graphId, long totalTimeMs, List<NodeExecution> executionOrder,
                                Metrics performanceMetrics, EarlyExit earlyExit) {
    // 正常结束时 Gson 省略 early_exit，保留课程样例的顶层字段。
    public PerformanceReport(String graphId, long totalTimeMs,
                             List<NodeExecution> executionOrder, Metrics performanceMetrics) {
        this(graphId, totalTimeMs, executionOrder, performanceMetrics, null);
    }

    public record EarlyExit(int finishedNodes, int totalNodes) {}

    public record NodeExecution(String nodeId, long startTimeMs, long endTimeMs,
                                long durationMs, int outputSize) {}

    public record Sample(long timestampMs, int activeThreads, int finishedNodes) {}

    /** outputBytes 是 Future 保留的输出数组总字节数。peakLiveBytes 是按最后一次使用模拟的峰值。 */
    public record Metrics(int peakMemoryMb, long outputBytes, long peakLiveBytes,
                          int maxConcurrency, String avgThreadUtilization,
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
