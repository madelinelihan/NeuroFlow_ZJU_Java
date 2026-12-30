import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.report.PerformanceReport;
import neuroflow.report.PerformanceReport.NodeExecution;
import neuroflow.report.PerformanceReport.Sample;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 先运行 run-monitor-demo.bat，再执行 java -cp "out;gson-2.13.2.jar" tests/PerformanceMonitorTest.java */
public final class PerformanceMonitorTest {
    public static void main(String[] args) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            GraphExecutor executor = new GraphExecutor(pool);
            checkFile(executor, "graph_high_parallel.json", 4);
            checkFile(executor, "graph_simple.json", 2);
            checkFile(executor, "graph_linear.json", 1);
            checkFile(executor, "graph_complex.json", 3);
            checkCounters(executor);
            checkEmptyAndFailed(executor);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void checkFile(GraphExecutor executor, String file, int expectedMax) throws Exception {
        ComputationalGraph graph = GraphLoader.load(Path.of(file));
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PerformanceMonitor monitor = new PerformanceMonitor(new PrintStream(log));
        Map<String, Future<double[]>> results = executor.execute(graph, monitor);
        PerformanceReport report = monitor.report();
        PerformanceReport.Metrics metrics = report.performanceMetrics();
        check(report.graphId().equals(graph.getGraphId()), "Graph id");
        check(metrics.maxConcurrency() == expectedMax, "Max concurrency: " + file);
        check(report.executionOrder().size() == graph.getNodes().size(), "Execution count");

        Map<String, Long> ends = new HashMap<>();
        long bytes = 0;
        long busyMs = 0;
        long previous = 0;
        for (NodeExecution record : report.executionOrder()) {
            Node node = graph.getNode(record.nodeId());
            check(record.startTimeMs() >= previous, "Start order");
            previous = record.startTimeMs();
            check(record.durationMs() == record.endTimeMs() - record.startTimeMs(), "Duration");
            for (Node parent : node.getDependencies()) {
                check(ends.get(parent.getId()) <= record.startTimeMs(), "Dependency ordering");
            }
            check(ends.put(record.nodeId(), record.endTimeMs()) == null, "Duplicate node");
            int length = results.get(node.getId()).get().length;
            check(record.outputSize() == length, "Output length");
            bytes += (long) length * Double.BYTES;
            busyMs += record.durationMs();
        }
        check(monitor.getPeakMemoryBytes() == bytes, "Array bytes");
        check(metrics.outputBytes() == bytes, "Reported output bytes");
        check(metrics.peakLiveBytes() > 0 && metrics.peakLiveBytes() <= bytes, "Live peak range");
        if (file.equals("graph_linear.json")) {
            check(bytes == 10L * 1024 * 1024 && metrics.peakLiveBytes() == 4L * 1024 * 1024,
                    "Five retained arrays, two logically live");
        }
        check(metrics.peakMemoryMb() == bytes / (1024 * 1024), "Whole MB");
        double utilization = Double.parseDouble(metrics.avgThreadUtilization().replace("%", ""));
        double estimate = 100.0 * busyMs / report.totalTimeMs() / 4;
        // 报告中每个时间戳取整到毫秒，实际利用率由纳秒计时得到。
        double tolerance = 25.0 * (results.size() + 4) / report.totalTimeMs() + 0.01;
        check(utilization > 0 && utilization <= 100 && Math.abs(utilization - estimate) <= tolerance,
                "Utilization");

        List<Sample> curve = metrics.parallelismCurve();
        check(log.toString().lines().count() == curve.size(), "Console vs. curve");
        long time = 0;
        int finished = 0;
        for (Sample s : curve) {
            check(s.timestampMs() >= time && s.timestampMs() <= report.totalTimeMs(), "Sample time");
            check(s.activeThreads() >= 0 && s.activeThreads() <= expectedMax, "Active threads");
            check(s.finishedNodes() >= finished && s.finishedNodes() <= results.size(), "Finished nodes");
            time = s.timestampMs();
            finished = s.finishedNodes();
        }
        check(finished == results.size() && curve.get(curve.size() - 1).activeThreads() == 0, "Final sample");
        if (expectedMax == 4) {
            check(log.toString().contains("active=4 "), "Missing active=4 in log");
            check(curve.stream().anyMatch(s -> s.activeThreads() == 4), "Missing active=4 in report");
            checkJson(report);
        }
        System.out.printf("PASS %s max=%d bytes=%d samples=%d%n", file, expectedMax, bytes, curve.size());
    }

    private static void checkJson(PerformanceReport report) throws Exception {
        Path file = Files.createTempFile("neuroflow-", ".json");
        try {
            report.writeTo(file);
            JsonObject actual = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            JsonObject expected = JsonParser.parseString(
                    Files.readString(Path.of("results/sample_report.json"))).getAsJsonObject();
            check(actual.keySet().equals(expected.keySet()), "Report fields");
            check(firstKeys(actual, "execution_order").equals(firstKeys(expected, "execution_order")),
                    "Execution fields");
            actual = actual.getAsJsonObject("performance_metrics");
            expected = expected.getAsJsonObject("performance_metrics");
            // 除新增的两个精确字节数，原样保留官方样例的所有指标。
            check(actual.remove("output_bytes").getAsLong() == report.performanceMetrics().outputBytes(),
                    "Serialized output bytes");
            check(actual.remove("peak_live_bytes").getAsLong() == report.performanceMetrics().peakLiveBytes(),
                    "Serialized live peak");
            check(actual.keySet().equals(expected.keySet()), "Original metric fields");
            check(firstKeys(actual, "parallelism_curve").equals(firstKeys(expected, "parallelism_curve")),
                    "Sample fields");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static Set<String> firstKeys(JsonObject object, String name) {
        return object.getAsJsonArray(name).get(0).getAsJsonObject().keySet();
    }

    private static void checkCounters(GraphExecutor executor) throws Exception {
        ComputationalGraph graph = new ComputationalGraph("counter-test");
        for (int i = 0; i < 1024; i++) {
            graph.addNode(new Node("n" + i, "add", new int[]{16, 16}, 0));
        }
        PerformanceMonitor monitor = new PerformanceMonitor(new PrintStream(new ByteArrayOutputStream()));
        executor.execute(graph, monitor);
        PerformanceReport report = monitor.report();
        check(report.executionOrder().size() == 1024, "Lost completion");
        check(report.performanceMetrics().peakMemoryMb() == 2, "Lost allocation");
        System.out.println("PASS 1024 concurrent updates, 2 MB");
    }

    private static void checkEmptyAndFailed(GraphExecutor executor) throws Exception {
        PrintStream sink = new PrintStream(new ByteArrayOutputStream());
        PerformanceMonitor empty = new PerformanceMonitor(sink);
        executor.execute(new ComputationalGraph("empty"), empty);
        PerformanceReport.Metrics metrics = empty.report().performanceMetrics();
        check(metrics.avgThreadUtilization().equals("0.00%") && metrics.outputBytes() == 0
                && metrics.peakLiveBytes() == 0, "Empty graph");
        ComputationalGraph bad = new ComputationalGraph("bad");
        bad.addNode(new Node("X", "unknown", new int[]{1, 1}, 0));
        PerformanceMonitor failed = new PerformanceMonitor(sink);
        try {
            executor.execute(bad, failed);
            throw new AssertionError("Expected task failure");
        } catch (ExecutionException e) {
            check(e.getCause() instanceof IllegalArgumentException, "Original failure");
        }
        try {
            failed.report();
            throw new AssertionError("Incomplete report accepted");
        } catch (IllegalStateException expected) {
            System.out.println("PASS empty graph and failed graph");
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
