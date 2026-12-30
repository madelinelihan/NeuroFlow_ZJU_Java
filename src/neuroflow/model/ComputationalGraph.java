package neuroflow.model;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ComputationalGraph {
    private final String graphId;
    // 保留 JSON 中的节点顺序，方便对照输入检查输出。
    private final Map<String, Node> nodes = new LinkedHashMap<>();

    public ComputationalGraph(String graphId) {
        if (graphId == null || graphId.isBlank()) {
            throw new IllegalArgumentException("Missing graph_id");
        }
        this.graphId = graphId;
    }

    public void addNode(Node node) {
        if (nodes.putIfAbsent(node.getId(), node) != null) {
            throw new IllegalArgumentException("Duplicate node id: " + node.getId());
        }
    }

    public void addEdge(String from, String to) {
        Node source = getNode(from);
        Node target = getNode(to);
        source.connectTo(target);
    }

    public Node getNode(String id) {
        Node node = nodes.get(id);
        if (node == null) {
            throw new IllegalArgumentException("Unknown node id: " + id);
        }
        return node;
    }

    public String getGraphId() {
        return graphId;
    }

    public Collection<Node> getNodes() {
        return Collections.unmodifiableCollection(nodes.values());
    }
}
