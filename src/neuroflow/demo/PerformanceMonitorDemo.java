package neuroflow.demo;

import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.report.PerformanceReport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 第四阶段示例。默认使用有四个独立源节点的图，便于观察 active=4。 */
public final class PerformanceMonitorDemo {
    public static void main(String[] args) {
        try {
            Path file = Path.of(args.length == 0 ? "graph_high_parallel.json" : args[0]);
            run(GraphLoader.load(file));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("ERROR: Demo interrupted");
            System.exit(1);
        } catch (IOException | ExecutionException | RuntimeException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(ComputationalGraph graph)
            throws InterruptedException, ExecutionException, IOException {
        ExecutorService pool = Executors.newFixedThreadPool(GraphExecutor.THREAD_COUNT);
        PerformanceMonitor monitor = new PerformanceMonitor();
        try {
            new GraphExecutor(pool).execute(graph, monitor);
        } finally {
            pool.shutdown();
        }

        PerformanceReport report = monitor.report();
        report.writeTo(Path.of("report.json"));
        PerformanceReport.Metrics metrics = report.performanceMetrics();
        System.out.printf("Graph=%s total=%dms maxConcurrency=%d utilization=%s "
                        + "peakMem=%dMB outputBytes=%d simulatedPeakLiveBytes=%d%n",
                report.graphId(), report.totalTimeMs(), metrics.maxConcurrency(),
                metrics.avgThreadUtilization(), metrics.peakMemoryMb(), metrics.outputBytes(), metrics.peakLiveBytes());
        System.out.println("Report: report.json");
    }
}
