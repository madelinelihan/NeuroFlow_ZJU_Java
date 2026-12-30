package neuroflow.executor;

import neuroflow.model.Node;
import simulator.TaskSimulator;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;

/** 按节点类型选择官方计算方法，并将上游 Future 封装到任务中。 */
public final class NodeTaskFactory {
    private NodeTaskFactory() {}

    // 可变参数在方法内就是 Future<double[]>[]，无上游时可直接调用 create(node)。
    @SafeVarargs
    public static NodeTask create(Node node, Future<double[]>... upstream) {
        Objects.requireNonNull(node, "Missing node");
        Objects.requireNonNull(upstream, "Missing upstream futures");

        // 即使上游已经执行完，仍然需要按原图的依赖数传入所有结果。
        int expected = node.getInitialInDegree();
        if (upstream.length != expected) {
            throw new IllegalArgumentException("Node " + node.getId() + " expects "
                    + expected + " inputs, got " + upstream.length);
        }

        // 仅复制 Future 引用。调用者之后修改参数数组不会改变任务的输入。
        List<Future<double[]>> inputs = new ArrayList<>(expected);
        for (int i = 0; i < upstream.length; i++) {
            if (upstream[i] == null) {
                throw new IllegalArgumentException("Missing input " + i + " for node " + node.getId());
            }
            inputs.add(upstream[i]);
        }

        // :: 引用方法，真正的调用发生在 NodeTask.call() 中。
        NodeTask.Operation operation = switch (node.getTaskType()) {
            case "matrix_multiply" -> TaskSimulator::matrixMultiply;
            case "relu"            -> TaskSimulator::relu;
            case "add"             -> TaskSimulator::add;
            case "softmax"         -> TaskSimulator::softmax;
            default -> throw new IllegalArgumentException(
                    "Unknown task_type for node " + node.getId() + ": " + node.getTaskType());
        };
        return new NodeTask(node, inputs, operation);
    }
}
