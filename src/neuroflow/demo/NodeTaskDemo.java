package neuroflow.demo;

import neuroflow.executor.NodeTask;
import neuroflow.executor.NodeTaskFactory;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 第二阶段示例。手动演示 A → B、C → D，动态调度留给 GraphExecutor。 */
public final class NodeTaskDemo {
    public static void main(String[] args) {
        try {
            ComputationalGraph graph = GraphLoader.load(Path.of("graph_simple.json"));
            runExample(graph);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("ERROR: Demo interrupted");
            System.exit(1);
        } catch (IOException | ExecutionException | RuntimeException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void runExample(ComputationalGraph graph)
            throws InterruptedException, ExecutionException {
        Node a = graph.getNode("A");
        Node b = graph.getNode("B");
        Node c = graph.getNode("C");
        Node d = graph.getNode("D");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            // 1. A 没有上游。submit 返回 Future，调用 get() 才取得 double[]。
            NodeTask taskA = NodeTaskFactory.create(a);
            Future<double[]> outputA = pool.submit(taskA);
            a.setOutput(outputA);
            awaitAndPrint(a);

            // 2. B 和 C 共用 A 的结果。先提交两个任务，再等待，允许并行执行。
            b.setOutput(pool.submit(NodeTaskFactory.create(b, a.getOutput())));
            c.setOutput(pool.submit(NodeTaskFactory.create(c, a.getOutput())));
            awaitAndPrint(b);
            awaitAndPrint(c);

            // 3. D 需要 B、C 两个结果。工厂按原图的依赖数检查参数。
            NodeTask taskD = NodeTaskFactory.create(d, b.getOutput(), c.getOutput());
            d.setOutput(pool.submit(taskD));
            awaitAndPrint(d);
        } finally {
            pool.shutdown();
        }
    }

    private static void awaitAndPrint(Node node) throws InterruptedException, ExecutionException {
        double[] result = node.getOutput().get();
        System.out.printf("%s  task=%s  inputs=%s  output=double[%d]%n",
                node.getId(), node.getTaskType(), node.getDependencies(), result.length);
    }
}
