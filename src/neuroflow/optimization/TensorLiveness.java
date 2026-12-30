package neuroflow.optimization;

import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;
import neuroflow.report.PerformanceReport.NodeExecution;

import java.util.HashMap;
import java.util.Map;

/** 按实际完成事件回放张量的逻辑生存期。只计算字节数，不修改任何 Future 或数组。 */
public final class TensorLiveness {
    private TensorLiveness() {}

    private static final class Tensor {
        final long bytes;
        int remaining;

        Tensor(long bytes, int remaining) {
            this.bytes = bytes;
            this.remaining = remaining;
        }
    }

    public static long peakBytes(ComputationalGraph graph, Iterable<NodeExecution> completions) {
        Map<Node, Tensor> live = new HashMap<>();
        long current = 0;
        long peak = 0;
        for (NodeExecution event : completions) {
            Node node = graph.getNode(event.nodeId());
            // 新输出产生时，输入仍然存在。先记录这一刻的峰值，再扣除用完的输入。
            long bytes = (long) event.outputSize() * Double.BYTES;
            live.put(node, new Tensor(bytes, node.getSuccessors().size()));
            current += bytes;
            peak = Math.max(peak, current);

            for (Node parent : node.getDependencies()) {
                Tensor input = live.get(parent);
                if (input == null) {
                    throw new IllegalArgumentException("Missing input " + parent + " for " + node);
                }
                if (--input.remaining == 0) {
                    current -= input.bytes;
                    live.remove(parent);
                }
            }
            // 没有下游的最终输出一直保留至整张图结束。
        }
        return peak;
    }
}
