package neuroflow.report;

import neuroflow.model.ComputationalGraph;
import neuroflow.model.Node;
import neuroflow.report.PerformanceReport.NodeExecution;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** DOT 只描述本轮运行，不启动 Graphviz，也不重新执行计算图。 */
public final class DotWriter {
    private DotWriter() {}

    public static void write(Path file, ComputationalGraph graph, PerformanceReport report) throws IOException {
        List<NodeExecution> order = report.executionOrder();
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            positions.put(order.get(i).nodeId(), i);
        }
        long firstStart = order.isEmpty() ? 0 : order.get(0).startTimeMs();
        try (BufferedWriter out = Files.newBufferedWriter(file)) {
            out.write("digraph NeuroFlow {\n");
            out.write("  graph [rankdir=LR, bgcolor=\"#F8FAFC\", pad=0.35, nodesep=0.32, ranksep=0.7,"
                    + " labelloc=t, labeljust=l, fontname=\"Arial\", fontsize=15, fontcolor=\"#18344F\",\n");
            out.write("         label=\"NeuroFlow   /   " + escape(report.graphId())
                    + "     " + order.size() + "/" + graph.getNodes().size() + " nodes     "
                    + report.totalTimeMs() + " ms     max active " + report.performanceMetrics().maxConcurrency()
                    + "\\l# start order     +ms from first start     arrows show dependencies\\l\"];\n");
            out.write("  node [shape=box, style=\"rounded,filled\", margin=\"0.20,0.14\", penwidth=1.4,"
                    + " fontname=\"Arial\", fontsize=12, fontcolor=\"#142C45\"];\n");
            out.write("  edge [color=\"#64748B\", penwidth=1.3, arrowsize=0.75];\n\n");

            // 使用 JSON 中的序号而非文件中的声明顺序。exit 后未执行的节点保留在原图中。
            for (Node node : graph.getNodes()) {
                String id = escape(node.getId());
                String task = escape(node.getTaskType());
                Integer index = positions.get(node.getId());
                out.write("  \"" + id + "\" [");
                if (index == null) {
                    out.write("label=\"" + id + "\\n" + task + "\\nNot run\", style=\"rounded,filled,dashed\","
                            + " color=\"#94A3B8\", fillcolor=\"#F1F5F9\", fontcolor=\"#475569\"");
                } else {
                    NodeExecution event = order.get(index);
                    out.write("label=\"#" + (index + 1) + "   " + id + "\\n" + task
                            + "\\n+" + (event.startTimeMs() - firstStart) + " ms   |   took "
                            + event.durationMs() + " ms\", " + colors(node.getTaskType()));
                }
                out.write("];\n");
            }
            // 编号表示本轮开始顺序。边只来自原 DAG，不能把并行节点串成链。
            out.write('\n');
            for (Node from : graph.getNodes()) {
                for (Node to : from.getSuccessors()) {
                    out.write("  \"" + escape(from.getId()) + "\" -> \"" + escape(to.getId()) + "\"");
                    if (!positions.containsKey(to.getId())) {
                        out.write(" [style=dashed, color=\"#94A3B8\"]");
                    }
                    out.write(";\n");
                }
            }
            out.write("}\n");
        }
    }

    private static String colors(String task) {
        return switch (task) {
            case "matrix_multiply" -> "color=\"#3474B8\", fillcolor=\"#E0EFFF\"";
            case "relu" -> "color=\"#0B887B\", fillcolor=\"#D9F5EF\"";
            case "add" -> "color=\"#B47817\", fillcolor=\"#FFF0CC\"";
            case "softmax" -> "color=\"#8252BA\", fillcolor=\"#F0E6FF\"";
            default -> "color=\"#64748B\", fillcolor=\"#FFFFFF\"";
        };
    }

    // DOT 中引号、反斜线和换行有特殊含义。节点 ID、任务类型均来自外部 JSON。
    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
    }
}
