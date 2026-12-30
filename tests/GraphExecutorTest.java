import neuroflow.executor.GraphExecutor;
import neuroflow.loader.CycleDetectedException;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 先运行 run-executor-demo.bat，再执行 java -cp "out;gson-2.13.2.jar" tests/GraphExecutorTest.java */
public final class GraphExecutorTest {
    // 在提交处计数，能发现重复提交，即使同一个 Future 只完成了一次。
    private static final class CountingPool extends ThreadPoolExecutor {
        final AtomicInteger submissions = new AtomicInteger();

        CountingPool() {
            super(4, 4, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable task) {
            submissions.incrementAndGet();
            super.execute(task);
        }
    }

    public static void main(String[] args) throws Exception {
        CountingPool pool = new CountingPool();
        // 测试线程设置总超时，避免错误的等待逻辑让测试永远不退出。
        ExecutorService driver = Executors.newSingleThreadExecutor();
        try {
            driver.submit(() -> {
                checkFiles(pool);
                checkIndependentBranches(pool);
                checkRepeatedRuns(pool);
                checkInterruption(pool);
                checkFailures(pool);
                return null;
            }).get(30, TimeUnit.SECONDS);
        } finally {
            driver.shutdownNow();
            pool.shutdownNow();
        }
    }

    private static void checkFiles(CountingPool pool) throws Exception {
        for (String file : List.of("graph_simple.json", "graph_linear.json",
                "graph_complex.json", "graph_high_parallel.json")) {
            ComputationalGraph graph = GraphLoader.load(Path.of(file));
            Set<Node> completed = ConcurrentHashMap.newKeySet();
            CountDownLatch fourRoots = new CountDownLatch(4);
            GraphExecutor executor = new GraphExecutor(pool, node -> {
                check(node.getOutput().isDone(), "Callback before output: " + node);
                check(completed.containsAll(node.getDependencies()), "Unfinished parent: " + node);
                check(completed.add(node), "Duplicate callback: " + node);
                if (file.equals("graph_high_parallel.json") && node.getInitialInDegree() == 0) {
                    // 四个源节点的回调必须能同时到达这里，串行执行会超时。
                    fourRoots.countDown();
                    await(fourRoots);
                }
            });
            pool.submissions.set(0);
            Map<String, Future<double[]>> results = executor.execute(graph);
            int size = graph.getNodes().size();
            check(pool.submissions.get() == size, "Wrong submission count");
            check(results.size() == size && completed.size() == size, "Incomplete graph");
            for (Node node : graph.getNodes()) {
                Future<double[]> result = results.get(node.getId());
                check(result == node.getOutput() && result.isDone(), "Wrong future: " + node);
                int[] dims = node.getOutputDims();
                check(result.get().length == dims[0] * dims[1], "Wrong tensor: " + node);
            }
            System.out.println("PASS " + file + " (" + size + " nodes, " + size + " submissions)");
        }
    }

    private static void checkIndependentBranches(CountingPool pool) throws Exception {
        // 逆序建图。B 的回调等待 C，A 完成后必须能独立启动 C。
        ComputationalGraph graph = graphOf("D", "C", "B", "A");
        graph.addEdge("A", "C");
        graph.addEdge("C", "D");
        graph.addEdge("B", "D");
        CountDownLatch cDone = new CountDownLatch(1);
        new GraphExecutor(pool, node -> {
            if (node.getId().equals("B")) {
                await(cDone);
            } else if (node.getId().equals("C")) {
                cDone.countDown();
            }
        }).execute(graph);
        System.out.println("PASS independent branches and reverse declaration order");
    }

    private static void checkRepeatedRuns(CountingPool pool) throws Exception {
        GraphExecutor executor = new GraphExecutor(pool);
        check(executor.execute(graphOf()).isEmpty(), "Empty graph");
        ComputationalGraph graph = graphOf("A", "B", "C", "D", "E");
        for (String parent : List.of("A", "B", "C", "D")) {
            graph.addEdge(parent, "E");
        }
        pool.submissions.set(0);
        Future<double[]> previous = null;
        for (int i = 0; i < 100; i++) {
            Future<double[]> current = executor.execute(graph).get("E");
            check(current != previous && current.isDone(), "Stale or unfinished result");
            previous = current;
        }
        check(pool.submissions.get() == 500, "Expected exactly 500 submissions");
        check(graph.getNode("E").getInitialInDegree() == 4, "Original graph modified");
        System.out.println("PASS 100 runs, 500 submissions, fresh results");
    }

    private static void checkInterruption(CountingPool pool) throws Exception {
        ComputationalGraph graph = graphOf("A", "B");
        graph.addEdge("A", "B");
        CountDownLatch aFinished = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        GraphExecutor executor = new GraphExecutor(pool, node -> {
            aFinished.countDown();
            await(resume);
        });
        // 暂停 A 的完成回调，确保主线程被中断时 B 还未提交。
        FutureTask<Map<String, Future<double[]>>> execution = new FutureTask<>(() -> executor.execute(graph));
        Thread caller = new Thread(execution);
        caller.start();
        try {
            await(aFinished);
            caller.interrupt();
            execution.get(5, TimeUnit.SECONDS);
            throw new AssertionError("Interruption ignored");
        } catch (ExecutionException e) {
            check(e.getCause() instanceof InterruptedException, "Missing interruption");
            check(graph.getNode("B").getOutput().isCancelled(), "B left waiting");
        } finally {
            resume.countDown();
        }
        System.out.println("PASS interrupted caller and pending output cancellation");
    }

    private static void checkFailures(CountingPool pool) throws Exception {
        GraphExecutor executor = new GraphExecutor(pool);
        ComputationalGraph bad = graphOf("A", "C");
        bad.addNode(new Node("B", "unknown", new int[]{1, 1}, 0));
        bad.addEdge("A", "B");
        bad.addEdge("B", "C");
        try {
            executor.execute(bad);
            throw new AssertionError("Missing task error");
        } catch (ExecutionException e) {
            check(e.getCause() instanceof IllegalArgumentException, "Missing original cause");
            check(bad.getNode("C").getOutput().isCancelled(), "Failed descendant not cancelled");
        }

        ComputationalGraph cyclic = graphOf("A", "B", "C");
        cyclic.addEdge("B", "C");
        cyclic.addEdge("C", "B");
        try {
            executor.execute(cyclic);
            throw new AssertionError("Undetected cycle");
        } catch (CycleDetectedException expected) {
            check(cyclic.getNode("B").getOutput().isCancelled(), "Cyclic node left waiting");
        }

        pool.shutdown();
        try {
            executor.execute(graphOf("A"));
            throw new AssertionError("Missing rejection");
        } catch (ExecutionException e) {
            check(e.getCause() instanceof RejectedExecutionException, "Missing rejection cause");
        }
        System.out.println("PASS invalid task, disconnected cycle and rejected submission");
    }

    private static ComputationalGraph graphOf(String... ids) {
        ComputationalGraph graph = new ComputationalGraph("test");
        for (String id : ids) {
            graph.addNode(new Node(id, "add", new int[]{1, 1}, 0));
        }
        return graph;
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(5, TimeUnit.SECONDS), "Parallel scheduling timed out");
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
