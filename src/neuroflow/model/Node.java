package neuroflow.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;

/** 一个计算任务，以及它与其他任务之间的直接依赖关系。 */
public final class Node {
    private final String id;
    private final String taskType;
    private final int[] outputDims;
    private final int computeTimeMs;

    private final List<Node> dependencies = new ArrayList<>(); // 我需要等谁
    private final List<Node> successors = new ArrayList<>();   // 谁需要等我

    // 提交前为 null。volatile 保证其他线程能看到新引用，结果由 Future.get() 获取。
    private volatile Future<double[]> output;

    public Node(String id, String taskType, int[] outputDims, int computeTimeMs) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing node id");
        }
        if (taskType == null || taskType.isBlank()) {
            throw new IllegalArgumentException("Missing task_type for " + id);
        }
        if (outputDims == null || outputDims.length != 2
                || outputDims[0] <= 0 || outputDims[1] <= 0
                || (long) outputDims[0] * outputDims[1] > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid output_dims for " + id);
        }
        if (computeTimeMs < 0) {
            throw new IllegalArgumentException("Negative compute_time_ms for " + id);
        }
        this.id = id;
        this.taskType = taskType;
        this.outputDims = outputDims.clone();
        this.computeTimeMs = computeTimeMs;
    }

    // 由同一包下的 ComputationalGraph 统一连边，同时维护两个方向。
    void connectTo(Node next) {
        successors.add(next);
        next.dependencies.add(this);
    }

    public String getId() {
        return id;
    }

    public String getTaskType() {
        return taskType;
    }

    public int[] getOutputDims() {
        return outputDims.clone();
    }

    public int getComputeTimeMs() {
        return computeTimeMs;
    }

    public List<Node> getDependencies() {
        return Collections.unmodifiableList(dependencies);
    }

    public List<Node> getSuccessors() {
        return Collections.unmodifiableList(successors);
    }

    public int getInitialInDegree() {
        return dependencies.size();
    }

    public Future<double[]> getOutput() {
        return output;
    }

    public void setOutput(Future<double[]> output) {
        this.output = Objects.requireNonNull(output, "Missing output future for " + id);
    }

    @Override
    public String toString() {
        return id;
    }
}
