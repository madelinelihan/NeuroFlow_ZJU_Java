package neuroflow.demo;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;
import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.optimization.OptimizationEngine.Strategy;
import neuroflow.optimization.TensorLiveness;
import neuroflow.report.PerformanceReport;
import neuroflow.report.PerformanceReport.NodeExecution;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 同一张图、同一线程池、同一统计口径，只有就绪任务的选择策略不同。 */
public final class OptimizationDemo {
    private static final int ROUNDS = 4;
    private static final double MIB = 1024.0 * 1024;

    private record Run(long totalTimeMs, int maxConcurrency, String avgThreadUtilization,
                       long outputBytes, long peakLiveBytes, List<String> completionOrder) {}
    private record Summary(double meanTimeMs, double meanPeakLiveBytes, List<Run> runs) {}
    private record Comparison(String graphId, Summary fifo, Summary releaseFirst,
                              double livePeakReductionPercent) {}

    public static void main(String[] args) {
        try {
            Path input = Path.of(args.length == 0 ? "graph_memory.json" : args[0]);
            Comparison result = compare(GraphLoader.load(input));
            try (Writer writer = Files.newBufferedWriter(Path.of("comparison.json"))) {
                new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                        .setPrettyPrinting().create().toJson(result, writer);
            }
            System.out.printf(Locale.ROOT, "Mean live peak reduction: %.2f%%  Report: comparison.json%n",
                    result.livePeakReductionPercent());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("ERROR: Comparison interrupted");
            System.exit(1);
        } catch (IOException | ExecutionException | RuntimeException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(1);
        }
    }

    private static Comparison compare(ComputationalGraph graph) throws InterruptedException, ExecutionException {
        ExecutorService pool = Executors.newFixedThreadPool(GraphExecutor.THREAD_COUNT);
        GraphExecutor fifo = new GraphExecutor(pool, Strategy.FIFO);
        GraphExecutor optimized = new GraphExecutor(pool, Strategy.RELEASE_FIRST);
        List<Run> before = new ArrayList<>();
        List<Run> after = new ArrayList<>();
        System.out.println("Graph: " + graph.getGraphId() + "  Pairs: " + ROUNDS);
        // 两种策略都保留采样，批量比较只显示每轮摘要。
        try (PrintStream quiet = new PrintStream(OutputStream.nullOutputStream())) {
            // 分别预热一次，不计入平均值。交替先后次序以减小顺序偏差。
            measure(graph, fifo, quiet);
            measure(graph, optimized, quiet);
            for (int i = 0; i < ROUNDS; i++) {
                if (i % 2 == 0) {
                    before.add(measure(graph, fifo, quiet));
                    after.add(measure(graph, optimized, quiet));
                } else {
                    after.add(measure(graph, optimized, quiet));
                    before.add(measure(graph, fifo, quiet));
                }
                Run a = before.get(i);
                Run b = after.get(i);
                if (a.outputBytes() != b.outputBytes()) {
                    throw new IllegalStateException("Output byte totals differ");
                }
                System.out.printf(Locale.ROOT, "Pair %d  FIFO: %d ms, %.3f MiB live"
                                + "  RELEASE_FIRST: %d ms, %.3f MiB live  Outputs: %d bytes each%n",
                        i + 1, a.totalTimeMs(), a.peakLiveBytes() / MIB,
                        b.totalTimeMs(), b.peakLiveBytes() / MIB, a.outputBytes());
            }
        } finally {
            pool.shutdown();
        }
        Summary a = summarize(before);
        Summary b = summarize(after);
        double reduction = a.meanPeakLiveBytes() == 0 ? 0
                : 100.0 * (a.meanPeakLiveBytes() - b.meanPeakLiveBytes()) / a.meanPeakLiveBytes();
        return new Comparison(graph.getGraphId(), a, b, reduction);
    }

    private static Run measure(ComputationalGraph graph, GraphExecutor executor, PrintStream quiet)
            throws InterruptedException, ExecutionException {
        PerformanceMonitor monitor = new PerformanceMonitor(quiet);
        executor.execute(graph, monitor);
        PerformanceReport report = monitor.report();
        PerformanceReport.Metrics metrics = report.performanceMetrics();
        List<NodeExecution> order = monitor.completionOrder();
        return new Run(report.totalTimeMs(), metrics.maxConcurrency(), metrics.avgThreadUtilization(),
                monitor.getPeakMemoryBytes(), TensorLiveness.peakBytes(graph, order),
                order.stream().map(NodeExecution::nodeId).toList());
    }

    private static Summary summarize(List<Run> runs) {
        return new Summary(runs.stream().mapToLong(Run::totalTimeMs).average().orElseThrow(),
                runs.stream().mapToLong(Run::peakLiveBytes).average().orElseThrow(), runs);
    }
}
