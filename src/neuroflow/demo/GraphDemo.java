package neuroflow.demo;

import neuroflow.loader.GraphLoader;
import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 第一阶段的练习入口，只读图、验图并打印初始状态。 */
public final class GraphDemo {
    public static void main(String[] args) {
        Path file = Path.of(args.length == 0 ? "graph_simple.json" : args[0]);
        try {
            ComputationalGraph graph = GraphLoader.load(file);
            System.out.println("Graph: " + graph.getGraphId());
            List<Node> ready = new ArrayList<>();
            for (Node node : graph.getNodes()) {
                int degree = node.getInitialInDegree();
                System.out.printf("%s  dependencies=%s  successors=%s  inDegree=%d%n",
                        node.getId(), node.getDependencies(), node.getSuccessors(), degree);
                if (degree == 0) {
                    ready.add(node);
                }
            }
            System.out.println("Initially ready: " + ready);
        } catch (IOException | RuntimeException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(1);
        }
    }
}
