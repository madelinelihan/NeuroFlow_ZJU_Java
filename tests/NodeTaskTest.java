import neuroflow.executor.NodeTask;
import neuroflow.executor.NodeTaskFactory;
import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/** 第二阶段的独立测试。编译运行演示后执行 java -cp "out;gson-2.13.2.jar" tests/NodeTaskTest.java */
public final class NodeTaskTest {
    public static void main(String[] args) throws Exception {
        // 用已知的合法顺序逐个验证节点，避免让测试承担调度器的职责。
        checkGraph("graph_simple.json", "A", "B", "C", "D");
        checkGraph("graph_high_parallel.json", "A", "B", "C", "D", "E");
        checkGraph("graph_linear.json", "A", "B", "C", "D", "E");
        checkGraph("graph_complex.json", "A", "D", "F", "C", "B", "E", "G");
        checkErrors();
    }

    private static void checkGraph(String file, String... order) throws Exception {
        ComputationalGraph graph = GraphLoader.load(Path.of(file));
        for (String id : order) {
            Node node = graph.getNode(id);
            // 数组只存储来自 Node.getOutput() 的 Future<double[]>。
            @SuppressWarnings("unchecked")
            Future<double[]>[] inputs = node.getDependencies().stream()
                    .map(Node::getOutput).toArray(Future[]::new);
            FutureTask<double[]> task = new FutureTask<>(NodeTaskFactory.create(node, inputs));
            node.setOutput(task);
            task.run();
            double[] result = node.getOutput().get();
            int[] dims = node.getOutputDims();
            if (result.length != dims[0] * dims[1]) {
                throw new AssertionError("Unexpected output size at " + id);
            }
            if (node.getTaskType().equals("softmax")
                    && Math.abs(Arrays.stream(result).sum() - 1.0) > 1e-9) {
                throw new AssertionError("Softmax output does not sum to 1 at " + id);
            }
        }
        System.out.println("PASS " + file + " (" + order.length + " nodes)");
    }

    private static void checkErrors() throws Exception {
        Node d = GraphLoader.load(Path.of("graph_simple.json")).getNode("D");
        Node unknown = new Node("X", "unknown", new int[]{1, 1}, 0);
        Future<double[]> ok = CompletableFuture.completedFuture(new double[1]);
        expect(IllegalArgumentException.class, () -> NodeTaskFactory.create(unknown));
        expect(IllegalArgumentException.class, () -> NodeTaskFactory.create(d, ok));
        expect(IllegalArgumentException.class, () -> NodeTaskFactory.create(d, ok, null));

        // 先创建任务，再让第二个输入失败。只有在 call() 中读取它才会得到异常。
        CompletableFuture<double[]> second = new CompletableFuture<>();
        NodeTask task = NodeTaskFactory.create(d, ok, second);
        second.completeExceptionally(new IllegalStateException("C failed"));
        expect(ExecutionException.class, task);

        CompletableFuture<double[]> first = new CompletableFuture<>();
        first.cancel(false);
        expect(CancellationException.class, NodeTaskFactory.create(d, first, ok));
        expect(IllegalStateException.class,
                NodeTaskFactory.create(d, ok, CompletableFuture.completedFuture(null)));
        System.out.println("PASS factory validation and upstream errors");
    }

    private static void expect(Class<? extends Exception> type, Callable<?> action) throws Exception {
        try {
            action.call();
        } catch (Exception e) {
            if (type.isInstance(e)) {
                return;
            }
            throw e;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
