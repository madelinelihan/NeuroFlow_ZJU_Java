package neuroflow.executor;

import neuroflow.model.Node;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** 一个节点对应一个任务。线程池调用 call()，返回的 double[] 成为节点的输出。 */
public final class NodeTask implements Callable<double[]> {
    // 官方模拟器的四个方法具有相同的参数和返回类型。
    @FunctionalInterface
    interface Operation {
        double[] compute(int[] dims, int ms);
    }

    private final Node node;
    private final List<Future<double[]>> inputs;
    private final Operation operation;

    NodeTask(Node node, List<Future<double[]>> inputs, Operation operation) {
        this.node = node;
        this.inputs = inputs;
        this.operation = operation;
    }

    @Override
    public double[] call() throws InterruptedException, ExecutionException {
        // 1. 源节点没有输入。其他节点必须成功取得每个上游的输出。
        for (Future<double[]> input : inputs) {
            double[] tensor = input.get();
            if (tensor == null) {
                throw new IllegalStateException("Null input tensor for node " + node.getId());
            }
        }

        // 2. 官方模拟器只接收维度和耗时，无需复制或重新计算输入张量。
        return operation.compute(node.getOutputDims(), node.getComputeTimeMs());
    }
}
