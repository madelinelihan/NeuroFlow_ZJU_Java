package neuroflow.loader;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.annotations.SerializedName;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

public final class GraphLoader {
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    // 这三个 record 只负责接收 JSON 数据。边里的 from、to 此时还是字符串。
    private record GraphData(@SerializedName("graph_id") String graphId,
                             List<NodeData> nodes, List<Edge> edges) {}

    private record NodeData(String id,
                            @SerializedName("task_type") String taskType,
                            @SerializedName("output_dims") int[] outputDims,
                            @SerializedName("compute_time_ms") Integer computeTimeMs) {}

    private record Edge(String from, String to) {}

    private GraphLoader() {}

    public static ComputationalGraph load(Path file) throws IOException {
        GraphData data;
        try (Reader reader = Files.newBufferedReader(file)) {
            data = GSON.fromJson(reader, GraphData.class);
        }
        if (data == null || data.nodes() == null || data.edges() == null) {
            throw new IllegalArgumentException("Expected nodes and edges arrays in " + file);
        }

        // 1. 先登记所有节点。节点在文件里出现的顺序不影响连边。
        ComputationalGraph graph = new ComputationalGraph(data.graphId());
        for (NodeData n : data.nodes()) {
            if (n == null || n.computeTimeMs() == null) {
                throw new IllegalArgumentException("Expected a node with compute_time_ms");
            }
            graph.addNode(new Node(n.id(), n.taskType(), n.outputDims(), n.computeTimeMs()));
        }

        // 2. 再将边两端的 ID 转换为节点之间的引用。
        for (Edge edge : data.edges()) {
            if (edge == null) {
                throw new IllegalArgumentException("Null edge in " + data.graphId());
            }
            graph.addEdge(edge.from(), edge.to());
        }

        // 3. 只模拟依赖消除，不调用 TaskSimulator。
        checkAcyclic(graph);
        return graph;
    }

    private static void checkAcyclic(ComputationalGraph graph) {
        // Kahn 算法只修改这份入度副本，保留原图供之后的执行器使用。
        Map<String, Integer> remaining = new HashMap<>();
        Queue<Node> ready = new ArrayDeque<>();
        for (Node node : graph.getNodes()) {
            int degree = node.getInitialInDegree();
            remaining.put(node.getId(), degree);
            if (degree == 0) {
                ready.add(node);
            }
        }

        int visited = 0;
        while (!ready.isEmpty()) {
            Node current = ready.remove();
            visited++;
            for (Node next : current.getSuccessors()) {
                int left = remaining.get(next.getId()) - 1;
                remaining.put(next.getId(), left);
                if (left == 0) {
                    ready.add(next);
                }
            }
        }

        if (visited != graph.getNodes().size()) {
            throw new CycleDetectedException(graph.getGraphId());
        }
    }
}
