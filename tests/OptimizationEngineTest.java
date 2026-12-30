import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.optimization.OptimizationEngine;
import neuroflow.optimization.OptimizationEngine.Strategy;
import neuroflow.optimization.TensorLiveness;
import neuroflow.report.PerformanceReport.NodeExecution;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/** 先运行 run-optimization-demo.bat，再执行 java -cp "out;gson-2.13.2.jar" tests/OptimizationEngineTest.java */
public final class OptimizationEngineTest {
    public static void main(String[] args) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        ExecutorService driver = Executors.newSingleThreadExecutor();
        try {
            driver.submit(() -> {
                checkSharedInput();
                checkPriority(pool);
                checkFiles(pool);
                checkRepeatAndRejection(pool);
                return null;
            }).get(30, TimeUnit.SECONDS);
        } finally {
            driver.shutdownNow();
            pool.shutdownNow();
        }
    }

    private static void checkSharedInput() {
        ComputationalGraph graph = new ComputationalGraph("shared");
        graph.addNode(node("A", 8));
        graph.addNode(node("B", 1));
        graph.addNode(node("C", 4));
        graph.addNode(node("D", 1));
        graph.addEdge("A", "B");
        graph.addEdge("A", "C");
        graph.addEdge("B", "D");
        graph.addEdge("C", "D");
        check(OptimizationEngine.releasePriority(graph.getNode("B")) == 32, "Shared priority");
        check(OptimizationEngine.releasePriority(graph.getNode("D")) == 40, "Join priority");
        // C 产生输出时 A、B、C 必须共存。D 执行时只剩 B、C 和 D。
        List<NodeExecution> order = graph.getNodes().stream()
                .map(n -> new NodeExecution(n.getId(), 0, 0, 0, n.getOutputDims()[1])).toList();
        check(TensorLiveness.peakBytes(graph, order) == (8 + 1 + 4) * 8, "Last consumer");
        System.out.println("PASS shared tensor kept until its last consumer");
    }

    private static void checkPriority(ExecutorService pool) throws Exception {
        ComputationalGraph graph = new ComputationalGraph("queue");
        for (String id : List.of("large", "small", "first", "second", "third")) {
            graph.addNode(node(id, id.equals("large") ? 32 : 1));
        }
        graph.addEdge("large", "first");
        graph.addEdge("large", "second");
        graph.addEdge("small", "third");
        OptimizationEngine queue = new OptimizationEngine(pool, 4, Strategy.RELEASE_FIRST);
        CountDownLatch holdThree = new CountDownLatch(1);
        CountDownLatch releaseOne = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(3);
        ConcurrentLinkedQueue<String> order = new ConcurrentLinkedQueue<>();
        try {
            // 四个位置全部占住，候选任务排队后只放开一个位置，验证出队顺序。
            for (int i = 0; i < 4; i++) {
                CountDownLatch gate = i == 3 ? releaseOne : holdThree;
                queue.submit(graph.getNode("large"), () -> await(gate), OptimizationEngineTest::reject);
            }
            for (String id : List.of("third", "first", "second")) {
                queue.submit(graph.getNode(id), () -> {
                    order.add(id);
                    done.countDown();
                }, OptimizationEngineTest::reject);
            }
            releaseOne.countDown();
            await(done);
            check(List.copyOf(order).equals(List.of("first", "second", "third")), "Ready order");
        } finally {
            holdThree.countDown();
            releaseOne.countDown();
        }
        System.out.println("PASS larger release first, FIFO on ties");
    }

    private static void checkFiles(ExecutorService pool) throws Exception {
        try (PrintStream quiet = new PrintStream(OutputStream.nullOutputStream())) {
            for (String file : List.of("graph_simple.json", "graph_linear.json", "graph_complex.json",
                    "graph_high_parallel.json", "graph_memory.json")) {
                ComputationalGraph graph = GraphLoader.load(java.nio.file.Path.of(file));
                for (Strategy strategy : Strategy.values()) {
                    PerformanceMonitor monitor = new PerformanceMonitor(quiet);
                    GraphExecutor executor = new GraphExecutor(pool, strategy);
                    Map<String, Future<double[]>> results = executor.execute(graph, monitor);
                    Set<Node> seen = ConcurrentHashMap.newKeySet();
                    List<NodeExecution> order = monitor.completionOrder();
                    long bytes = 0;
                    for (NodeExecution step : order) {
                        Node n = graph.getNode(step.nodeId());
                        check(seen.containsAll(n.getDependencies()), "Early node " + n);
                        check(seen.add(n), "Duplicate node " + n);
                        Future<double[]> f = results.get(n.getId());
                        check(f == n.getOutput() && f.isDone(), "Missing future " + n);
                        int[] dims = n.getOutputDims();
                        check(f.get().length == dims[0] * dims[1], "Wrong output " + n);
                        bytes += (long) f.get().length * Double.BYTES;
                    }
                    check(seen.size() == graph.getNodes().size(), "Missing nodes");
                    check(bytes == monitor.getPeakMemoryBytes(), "Allocated bytes");
                    long peak = TensorLiveness.peakBytes(graph, order);
                    var metrics = monitor.report().performanceMetrics();
                    check(metrics.outputBytes() == bytes && metrics.peakLiveBytes() == peak,
                            "Report must use actual completion order");
                    check(peak > 0 && peak <= bytes, "Invalid live bytes");
                    if (file.equals("graph_linear.json")) {
                        check(peak == 4L * 1024 * 1024, "Two live arrays in a chain");
                    }
                    System.out.printf("PASS %s %s allocated=%d livePeak=%d%n", file, strategy, bytes, peak);
                }
            }
        }
    }

    private static void checkRepeatAndRejection(ExecutorService pool) throws Exception {
        GraphExecutor executor = new GraphExecutor(pool, Strategy.RELEASE_FIRST);
        ComputationalGraph graph = new ComputationalGraph("many");
        graph.addNode(node("sink", 1));
        for (int i = 0; i < 100; i++) {
            graph.addNode(node("p" + i, 1));
            graph.addEdge("p" + i, "sink");
        }
        for (int i = 0; i < 50; i++) {
            check(executor.execute(graph).get("sink").isDone(), "Unfinished join");
        }
        pool.shutdown();
        try {
            executor.execute(graph);
            throw new AssertionError("Expected rejection");
        } catch (ExecutionException e) {
            check(e.getCause() instanceof RejectedExecutionException, "Rejection cause");
            check(graph.getNode("sink").getOutput().isCancelled(), "Blocked descendant");
        }
        System.out.println("PASS 50 runs of 100-way join and rejected submission");
    }

    private static Node node(String id, int size) {
        return new Node(id, "add", new int[]{1, size}, 0);
    }

    private static void reject(Throwable cause) {
        throw new AssertionError(cause);
    }

    private static void await(CountDownLatch gate) {
        try {
            check(gate.await(5, TimeUnit.SECONDS), "Timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
