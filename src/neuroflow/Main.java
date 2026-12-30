package neuroflow;

import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.optimization.OptimizationEngine.Strategy;
import neuroflow.report.PerformanceReport;
import neuroflow.report.ResultWriter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 第 4.7 节：一次启动执行一张图。主线程负责等待执行结束和写报告。 */
public final class Main {
    private static final String USAGE = "java -jar NeuroFlow.jar --graph <file> --reportDir <dir>";

    private Main() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(USAGE);
            System.out.println("Writes report.json and matching .json / .dot files in --reportDir");
            System.out.println("status  Print a live snapshot");
            System.out.println("exit    Finish running nodes and save the report");
            return;
        }
        try {
            run(Options.parse(args));
        } catch (Exception error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String message = error.getMessage();
            System.err.println("ERROR: " + (message == null ? error.getClass().getSimpleName() : message));
            System.exit(1);
        }
    }

    private record Options(Path graph, Path reportDir) {
        static Options parse(String[] args) {
            Path graph = null;
            Path reportDir = null;
            for (int i = 0; i < args.length; i += 2) {
                String option = args[i];
                if (i + 1 >= args.length || args[i + 1].isBlank() || args[i + 1].startsWith("--")) {
                    throw new IllegalArgumentException("Missing value for " + option + ". Usage: " + USAGE);
                }
                Path value = Path.of(args[i + 1]);
                if (option.equals("--graph") && graph == null) {
                    graph = value;
                } else if (option.equals("--reportDir") && reportDir == null) {
                    reportDir = value;
                } else {
                    throw new IllegalArgumentException("Unknown or duplicate option " + option);
                }
            }
            if (graph == null || reportDir == null) {
                throw new IllegalArgumentException("Usage: " + USAGE);
            }
            return new Options(graph, reportDir);
        }
    }

    private static void run(Options options) throws Exception {
        if (Files.exists(ResultWriter.LATEST) && Files.isSameFile(options.graph(), ResultWriter.LATEST)) {
            throw new IllegalArgumentException("Input graph conflicts with the output report.json");
        }
        ComputationalGraph graph = GraphLoader.load(options.graph());
        PerformanceMonitor monitor = new PerformanceMonitor();
        Commands commands = new Commands(monitor);
        ExecutorService pool = Executors.newFixedThreadPool(GraphExecutor.THREAD_COUNT);
        PerformanceReport report;
        try {
            GraphExecutor executor = new GraphExecutor(pool, Strategy.RELEASE_FIRST);
            commands.start();
            executor.execute(graph, monitor, () -> commands.exitRequested);
            report = monitor.report();
        } catch (CancellationException stopped) {
            if (!commands.exitRequested) {
                throw stopped;
            }
            report = monitor.reportOnExit();
        } finally {
            // execute 已等待本轮任务收尾，即使计算异常也要关闭线程池。
            pool.shutdown();
        }
        if (commands.failure != null) {
            throw commands.failure;
        }
        Path file = ResultWriter.write(options.reportDir(), report, graph);
        PerformanceReport.Metrics metrics = report.performanceMetrics();
        System.out.printf("%s %s finished=%d/%d time=%dms maxConcurrency=%d utilization=%s peakMem=%dMB%n",
                report.earlyExit() == null ? "Completed" : "Stopped", graph.getGraphId(),
                report.executionOrder().size(), graph.getNodes().size(), report.totalTimeMs(),
                metrics.maxConcurrency(), metrics.avgThreadUtilization(), metrics.peakMemoryMb());
        System.out.printf("Output arrays: %d bytes, simulated live peak: %d bytes%n",
                metrics.outputBytes(), metrics.peakLiveBytes());
        System.out.println("Latest: " + ResultWriter.LATEST);
        System.out.println("DOT: " + ResultWriter.dotPath(file));
        System.out.println("Report: " + file);
    }

    /** readLine 可能一直等待键盘输入，守护线程不会阻止批处理在图执行完毕时退出。 */
    private static final class Commands extends Thread {
        private final PerformanceMonitor monitor;
        private volatile boolean exitRequested;
        private volatile Exception failure;

        Commands(PerformanceMonitor monitor) {
            super("neuroflow-commands");
            this.monitor = monitor;
            setDaemon(true);
        }

        @Override
        public void run() {
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
            try {
                String line;
                while ((line = input.readLine()) != null) {
                    switch (line.strip()) {
                        case "" -> { }
                        case "status" -> System.out.println("STATUS " + monitor.snapshot());
                        case "exit" -> {
                            exitRequested = true;
                            return;
                        }
                        default -> throw new IllegalArgumentException("Expected status or exit");
                    }
                }
                // EOF 表示没有更多命令，继续执行整张图。
            } catch (IOException | RuntimeException error) {
                failure = error;
                exitRequested = true;
            }
        }
    }
}
