package neuroflow.executor;

import neuroflow.loader.CycleDetectedException;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;
import neuroflow.monitor.PerformanceMonitor;
import neuroflow.optimization.OptimizationEngine;
import neuroflow.optimization.OptimizationEngine.Strategy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 动态拓扑调度。线程池由调用方提供并关闭，执行期间图结构保持不变。 */
public final class GraphExecutor {
    public static final int THREAD_COUNT = 4;
    private final ExecutorService pool;
    private final Strategy strategy;
    private final Consumer<Node> onNodeCompleted;

    public GraphExecutor(ExecutorService pool) {
        this(pool, Strategy.FIFO);
    }

    public GraphExecutor(ExecutorService pool, Strategy strategy) {
        this(pool, strategy, node -> {});
    }

    /** 可选的完成通知供演示记录执行顺序。它由工作线程并发调用，应快速返回。 */
    public GraphExecutor(ExecutorService pool, Consumer<Node> onNodeCompleted) {
        this(pool, Strategy.FIFO, onNodeCompleted);
    }

    public GraphExecutor(ExecutorService pool, Strategy strategy, Consumer<Node> onNodeCompleted) {
        this.pool = Objects.requireNonNull(pool, "Missing executor service");
        this.strategy = Objects.requireNonNull(strategy, "Missing scheduling strategy");
        this.onNodeCompleted = Objects.requireNonNull(onNodeCompleted, "Missing completion listener");
    }

    /** 每次执行都重新建立入度和输出，前一次返回的 Future 不会被复用。 */
    public Map<String, Future<double[]>> execute(ComputationalGraph graph)
            throws InterruptedException, ExecutionException {
        return new Execution(graph, null, () -> false).run();
    }

    /** 带监控执行。无论正常结束、任务失败还是调用方中断，都回收本轮采样线程。 */
    public Map<String, Future<double[]>> execute(ComputationalGraph graph, PerformanceMonitor monitor)
            throws InterruptedException, ExecutionException {
        return execute(graph, monitor, () -> false);
    }

    /** exit 只阻止新计算。运行中的节点完成后，未完成的图以 CancellationException 结束。 */
    public Map<String, Future<double[]>> execute(ComputationalGraph graph, PerformanceMonitor monitor,
                                                 BooleanSupplier exitRequested)
            throws InterruptedException, ExecutionException {
        monitor.start(graph, THREAD_COUNT);
        try {
            return new Execution(graph, monitor, exitRequested).run();
        } finally {
            monitor.stop();
        }
    }

    private final class Execution {
        private final ComputationalGraph graph;
        private final PerformanceMonitor monitor;
        private final BooleanSupplier exitRequested;
        private final OptimizationEngine scheduler = new OptimizationEngine(pool, THREAD_COUNT, strategy);
        private final ConcurrentHashMap<String, Integer> inDegree = new ConcurrentHashMap<>();
        // 只在提交首个任务前写入映射。工作线程只读取映射，完成各自的 Future。
        private final Map<String, CompletableFuture<double[]>> outputs = new LinkedHashMap<>();
        private final AtomicReference<ExecutionException> failure = new AtomicReference<>();
        private final CountDownLatch finished = new CountDownLatch(1);

        // 尚未结束的提交和回调。初始的 1 代表主线程还在提交源节点。
        private final AtomicInteger pending = new AtomicInteger(1);

        Execution(ComputationalGraph graph, PerformanceMonitor monitor, BooleanSupplier exitRequested) {
            this.graph = graph;
            this.monitor = monitor;
            this.exitRequested = Objects.requireNonNull(exitRequested);
            for (Node node : graph.getNodes()) {
                inDegree.put(node.getId(), node.getInitialInDegree());
                CompletableFuture<double[]> output = new CompletableFuture<>();
                outputs.put(node.getId(), output);
                node.setOutput(output);
            }
        }

        Map<String, Future<double[]>> run() throws InterruptedException, ExecutionException {
            // 1. 只看原始入度。扫描期间，工作线程可能已把下游的动态入度减到了 0。
            for (Node node : graph.getNodes()) {
                if (exitRequested.getAsBoolean()) {
                    break;
                }
                if (node.getInitialInDegree() == 0) {
                    submit(node);
                }
            }
            finishOne();

            try {
                finished.await();
                ExecutionException error = failure.get();
                if (error != null) {
                    throw error;
                }
                if (outputs.values().stream().anyMatch(output -> !output.isDone() || output.isCancelled())) {
                    if (exitRequested.getAsBoolean()) {
                        throw new CancellationException("Execution stopped by exit");
                    }
                    // 手工构建的图可能绕过了 GraphLoader。
                    throw new CycleDetectedException(graph.getGraphId());
                }
                return Collections.unmodifiableMap(outputs);
            } catch (InterruptedException | ExecutionException | CycleDetectedException | CancellationException e) {
                // 让未运行的节点也进入终态，避免下游查询结果时一直等待。
                outputs.values().forEach(output -> output.cancel(false));
                throw e;
            }
        }

        private void submit(Node node) {
            if (failure.get() != null || exitRequested.getAsBoolean()) {
                return;
            }
            pending.incrementAndGet();
            CompletableFuture<double[]> output = outputs.get(node.getId());
            output.whenComplete((value, error) -> onComplete(node, error));
            if (output.isCancelled()) {
                return; // 已取消的 Future 在注册回调时就会触发 onComplete。
            }

            try {
                // 2. 从本次执行的映射中取出所有上游 Future，沿用第二阶段的任务工厂。
                @SuppressWarnings("unchecked")
                Future<double[]>[] inputs = node.getDependencies().stream()
                        .map(parent -> outputs.get(parent.getId())).toArray(Future[]::new);
                NodeTask task = NodeTaskFactory.create(node, inputs);
                scheduler.submit(node, () -> runTask(node, task, output), output::completeExceptionally);
            } catch (RuntimeException | Error error) {
                // 工厂校验失败或线程池拒绝提交时，也必须触发同一个完成回调。
                output.completeExceptionally(error);
            }
        }

        private void runTask(Node node, NodeTask task, CompletableFuture<double[]> output) {
            // 任务在队列中等待时，其他分支可能已经失败，或调用方已被中断。
            if (failure.get() != null || output.isCancelled() || exitRequested.getAsBoolean()) {
                output.cancel(false);
                return;
            }
            try {
                // complete 会触发下游调度，先结束当前节点的计时，避免把回调也算成计算。
                double[] result = monitor == null ? task.call() : monitor.measure(node.getId(), task);
                output.complete(result);
            } catch (Throwable error) {
                output.completeExceptionally(error);
            }
        }

        private void onComplete(Node node, Throwable error) {
            try {
                if (error != null) {
                    // exit 取消排队中的任务，真正的计算异常仍需上报。
                    if (!(error instanceof CancellationException && exitRequested.getAsBoolean())) {
                        recordFailure(node, error);
                    }
                    return;
                }
                onNodeCompleted.accept(node);
                if (exitRequested.getAsBoolean()) {
                    return;
                }
                // 3. 每条边只减一次。只有把剩余入度从 1 减到 0 的线程能提交下游。
                for (Node next : node.getSuccessors()) {
                    int left = inDegree.merge(next.getId(), -1, Integer::sum);
                    if (left == 0) {
                        submit(next);
                    }
                }
            } catch (RuntimeException | Error callbackError) {
                recordFailure(node, callbackError);
            } finally {
                // 在登记好所有新任务后再退出，避免主线程在两代任务之间提前返回。
                finishOne();
            }
        }

        private void recordFailure(Node node, Throwable error) {
            failure.compareAndSet(null, new ExecutionException(
                    "Node " + node.getId() + " failed: " + error, error));
        }

        private void finishOne() {
            if (pending.decrementAndGet() == 0) {
                finished.countDown();
            }
        }
    }
}
