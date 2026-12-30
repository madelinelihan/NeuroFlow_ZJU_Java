package neuroflow.demo;

import neuroflow.executor.GraphExecutor;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** 第三阶段示例。只传入整张图，节点提交顺序由 GraphExecutor 决定。 */
public final class GraphExecutorDemo {
    private record Completion(long time, String thread, String id) {}

    public static void main(String[] args) {
        try {
            Path file = Path.of(args.length == 0 ? "graph_simple.json" : args[0]);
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

    private static void run(ComputationalGraph graph) throws InterruptedException, ExecutionException {
        ExecutorService pool = Executors.newFixedThreadPool(GraphExecutor.THREAD_COUNT);
        try {
            // 工作线程只记录完成事件，主线程在执行结束后统一打印。
            ConcurrentLinkedQueue<Completion> events = new ConcurrentLinkedQueue<>();
            GraphExecutor executor = new GraphExecutor(pool, node -> events.add(
                    new Completion(System.nanoTime(), Thread.currentThread().getName(), node.getId())));

            System.out.println("Graph: " + graph.getGraphId());
            long start = System.nanoTime();
            Map<String, Future<double[]>> results = executor.execute(graph);
            long elapsed = System.nanoTime() - start;

            for (Completion event : events) {
                double[] output = results.get(event.id()).get();
                System.out.printf("[%4d ms] %s  finished=%s  output=double[%d]%n",
                        TimeUnit.NANOSECONDS.toMillis(event.time() - start),
                        event.thread(), event.id(), output.length);
            }
            System.out.printf("Completed %d nodes in %d ms%n",
                    results.size(), TimeUnit.NANOSECONDS.toMillis(elapsed));
        } finally {
            pool.shutdown();
        }
    }
}
