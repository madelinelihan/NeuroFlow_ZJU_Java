import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 运行 test-cli.bat。子进程只拿到独立 JAR 和指定的图，输出写入 out 下的新目录。 */
public final class CliTest {
    private enum Input { OPEN, EOF, STATUS_AND_EXIT }

    public static void main(String[] args) throws Exception {
        Files.createDirectories(Path.of("out"));
        Path dir = Files.createTempDirectory(Path.of("out"), "cli-");
        Files.copy(Path.of("NeuroFlow.jar"), dir.resolve("NeuroFlow.jar"));
        Path reports = dir.resolve("test results");
        for (String name : List.of("simple", "linear", "complex", "high_parallel")) {
            Path graph = Path.of("graph_" + name + ".json").toAbsolutePath();
            String log = run(dir, Input.OPEN, true, "--graph", graph.toString(), "--reportDir", "test results");
            JsonObject input = read(graph);
            String id = input.get("graph_id").getAsString();
            Path archive = singleReport(reports, id);
            check(Files.mismatch(archive, dir.resolve("report.json")) == -1, "Latest report differs");
            JsonObject report = read(archive);
            check(report.keySet().equals(read(Path.of("results/sample_report.json")).keySet()), "Report fields");
            check(report.get("graph_id").getAsString().equals(id), "Graph id");
            check(report.get("total_time_ms").getAsLong() > 0, "Total time");
            int count = input.getAsJsonArray("nodes").size();
            checkFinished(report, count);
            checkDot(archive, input, report);
            JsonObject metrics = report.getAsJsonObject("performance_metrics");
            if (name.equals("simple")) {
                check(metrics.get("output_bytes").getAsLong() == 524288
                        && metrics.get("peak_live_bytes").getAsLong() == 393216
                        && metrics.get("peak_memory_mb").getAsInt() == 0, "Sub-MiB metrics");
            }
            if (name.equals("high_parallel")) {
                check(log.contains(" active=4 "), "No active=4 sample");
                check(report.getAsJsonObject("performance_metrics").get("max_concurrency").getAsInt() == 4,
                        "Max concurrency");
            }
            System.out.println("PASS " + id + " (" + count + " nodes, exit code 0)");
        }

        Path first = singleReport(reports, "simple_parallel");
        String original = Files.readString(first);
        String originalDot = Files.readString(dotPath(first));
        run(dir, Input.EOF, true, "--reportDir", "test results", "--graph",
                Path.of("graph_simple.json").toAbsolutePath().toString());
        check(Files.readString(first).equals(original), "Existing report changed");
        check(Files.readString(dotPath(first)).equals(originalDot), "Existing DOT changed");
        try (var files = Files.list(reports)) {
            check(files.filter(file -> file.getFileName().toString().matches("simple_parallel_\\d+\\.json"))
                    .count() == 2, "Missing second report");
        }
        System.out.println("PASS EOF, reversed argument order and repeated graph");
        checkCommands(dir);
        checkSpecialGraphs(dir);
        checkErrors(dir);
        System.out.println("PASS CLI. Reports: " + reports);
    }

    private static void checkCommands(Path dir) throws Exception {
        // 四个节点计算、一个已就绪但仍在排队、一个等待上游。看到 active=4 后再发命令。
        JsonObject graph = read(Path.of("graph_high_parallel.json"));
        JsonArray nodes = graph.getAsJsonArray("nodes");
        JsonObject extra = nodes.get(0).getAsJsonObject().deepCopy();
        extra.addProperty("id", "F");
        nodes.add(extra);
        nodes.forEach(node -> node.getAsJsonObject().addProperty("compute_time_ms", 500));
        Files.writeString(dir.resolve("interactive graph.json"), graph.toString());
        String log = run(dir, Input.STATUS_AND_EXIT, true, "--graph", "interactive graph.json",
                "--reportDir", "partial");
        check(log.lines().anyMatch(s -> s.startsWith("STATUS [time=") && s.contains(" active=4 ")), log);
        check(log.contains("Stopped high_parallel finished=4/6"), log);
        Path archive = singleReport(dir.resolve("partial"), "high_parallel");
        check(Files.mismatch(archive, dir.resolve("report.json")) == -1, "Latest partial report differs");
        JsonObject report = read(archive);
        checkFinished(report, 4);
        checkDot(archive, graph, report);
        String dot = Files.readString(dotPath(archive));
        check(dot.contains("\"E\" [label=\"E\\nadd\\nNot run\"")
                && dot.contains("\"F\" [label=\"F\\nmatrix_multiply\\nNot run\"")
                && dot.contains("\"A\" -> \"E\" [style=dashed"), "Unfinished nodes and edges");
        JsonObject metrics = report.getAsJsonObject("performance_metrics");
        check(metrics.get("output_bytes").getAsLong() == 2097152
                && metrics.get("peak_live_bytes").getAsLong() == 2097152, "Partial output bytes");
        JsonObject exit = report.getAsJsonObject("early_exit");
        check(exit.get("finished_nodes").getAsInt() == 4 && exit.get("total_nodes").getAsInt() == 6,
                "Incorrect early_exit");
        System.out.println("PASS status and exit (4/6 finished)");
    }

    private static Path dotPath(Path report) {
        return report.resolveSibling(report.getFileName().toString().replaceFirst("\\.json$", ".dot"));
    }

    private static void checkDot(Path archive, JsonObject graph, JsonObject report) throws Exception {
        String dot = Files.readString(dotPath(archive));
        check(dot.startsWith("digraph NeuroFlow {") && dot.stripTrailing().endsWith("}"), "DOT structure");
        JsonArray order = report.getAsJsonArray("execution_order");
        long start = order.isEmpty() ? 0 : order.get(0).getAsJsonObject().get("start_time_ms").getAsLong();
        for (int i = 0; i < order.size(); i++) {
            JsonObject event = order.get(i).getAsJsonObject();
            String id = event.get("node_id").getAsString();
            long offset = event.get("start_time_ms").getAsLong() - start;
            String time = "+" + offset + " ms   |   took " + event.get("duration_ms").getAsLong() + " ms";
            String label = "\"" + id + "\" [label=\"#" + (i + 1) + "   " + id + "\\n";
            check(dot.lines().anyMatch(s -> s.contains(label) && s.contains(time)), "DOT order/time for " + id);
        }
        JsonArray edges = graph.getAsJsonArray("edges");
        check(dot.lines().filter(line -> line.contains(" -> ")).count() == edges.size(), "Extra DOT edges");
        edges.forEach(value -> {
            JsonObject edge = value.getAsJsonObject();
            check(dot.contains(edge.get("from") + " -> " + edge.get("to")), "Missing edge " + edge);
        });
    }

    private static void checkSpecialGraphs(Path dir) throws Exception {
        JsonObject graph = read(Path.of("graph_simple.json"));
        graph.addProperty("graph_id", "quoted");
        String id = "输入\"x\\y\nz";
        graph.getAsJsonArray("nodes").get(0).getAsJsonObject().addProperty("id", id);
        graph.getAsJsonArray("edges").forEach(edge -> {
            if (edge.getAsJsonObject().get("from").getAsString().equals("A")) {
                edge.getAsJsonObject().addProperty("from", id);
            }
        });
        Files.writeString(dir.resolve("quoted.json"), graph.toString());
        run(dir, Input.EOF, true, "--graph", "quoted.json", "--reportDir", "special");
        Path special = dir.resolve("special");
        String dot = Files.readString(dotPath(singleReport(special, "quoted")));
        check(dot.contains("\"输入\\\"x\\\\y\\nz\" -> \"B\";"), "Escaped UTF-8 DOT identifier");

        Files.writeString(dir.resolve("empty.json"), "{\"graph_id\":\"empty\",\"nodes\":[],\"edges\":[]}");
        run(dir, Input.EOF, true, "--graph", "empty.json", "--reportDir", "special");
        Path empty = singleReport(special, "empty");
        checkFinished(read(empty), 0);
        checkDot(empty, read(dir.resolve("empty.json")), read(empty));
        System.out.println("PASS DOT order, timings, dependencies, special identifiers and empty graph");
    }

    private static void checkErrors(Path dir) throws Exception {
        String latest = Files.readString(dir.resolve("report.json"));
        run(dir, Input.EOF, false, "--graph", "missing.json");
        run(dir, Input.EOF, false, "--graph", "missing.json", "--reportDir", "errors");
        run(dir, Input.EOF, false, "--graph", "a", "--graph", "b", "--reportDir", "errors");
        JsonObject graph = read(Path.of("graph_simple.json"));
        JsonArray edges = graph.getAsJsonArray("edges");
        edges.add(JsonParser.parseString("{\"from\":\"D\",\"to\":\"A\"}"));
        Files.writeString(dir.resolve("cycle.json"), graph.toString());
        String cycle = run(dir, Input.EOF, false, "--graph", "cycle.json", "--reportDir", "errors");
        check(cycle.contains("Cycle detected"), cycle);
        edges.remove(edges.size() - 1);
        graph.getAsJsonArray("nodes").get(0).getAsJsonObject().addProperty("task_type", "unknown");
        Files.writeString(dir.resolve("bad.json"), graph.toString());
        String bad = run(dir, Input.EOF, false, "--graph", "bad.json", "--reportDir", "errors");
        check(bad.contains("Unknown task_type"), bad);
        Files.writeString(dir.resolve("unsafe.json"), "{\"graph_id\":\"../outside\",\"nodes\":[],\"edges\":[]}");
        run(dir, Input.EOF, false, "--graph", "unsafe.json", "--reportDir", "errors");
        check(!Files.exists(dir.resolve("errors")), "Failed runs should not generate reports");
        run(dir, Input.EOF, false, "--graph", Path.of("graph_simple.json").toAbsolutePath().toString(),
                "--reportDir", "bad.json");
        check(Files.readString(dir.resolve("report.json")).equals(latest), "Error replaced last good report");
        Path conflict = Files.createDirectory(dir.resolve("conflict"));
        Files.copy(dir.resolve("NeuroFlow.jar"), conflict.resolve("NeuroFlow.jar"));
        Path input = conflict.resolve("report.json");
        Files.copy(dir.resolve("empty.json"), input);
        run(conflict, Input.EOF, false, "--graph", "report.json", "--reportDir", "reports");
        check(Files.mismatch(input, dir.resolve("empty.json")) == -1, "Overwrote input graph");
        Files.delete(input);
        Files.createDirectory(input);
        run(conflict, Input.EOF, false, "--graph", "../empty.json", "--reportDir", "reports");
        try (var files = Files.list(conflict.resolve("reports"))) {
            check(files.findAny().isEmpty(), "Half-published files after failed snapshot");
        }
        System.out.println("PASS invalid arguments, input, cycle, task, filename and output path");
    }

    private static String run(Path dir, Input input, boolean success, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java")
                .toString(), "-jar", "NeuroFlow.jar"));
        command.addAll(List.of(args));
        Process child = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        // 若主线程错误地等待读命令，测试应超时失败，不能永久挂起。
        child.onExit().orTimeout(15, TimeUnit.SECONDS).exceptionally(error -> child.destroyForcibly());
        StringBuilder log = new StringBuilder();
        try (BufferedReader output = child.inputReader()) {
            PrintWriter keyboard = new PrintWriter(child.getOutputStream(), true);
            if (input == Input.EOF) {
                keyboard.close();
            }
            String line;
            boolean sent = false;
            while ((line = output.readLine()) != null) {
                log.append(line).append('\n');
                if (input == Input.STATUS_AND_EXIT && !sent && line.contains(" active=4 ")) {
                    keyboard.println("status");
                    keyboard.println("exit");
                    sent = true;
                }
            }
            int code = child.waitFor();
            check(success ? code == 0 : code != 0 && log.toString().lines().anyMatch(s -> s.startsWith("ERROR: ")),
                    command + " returned " + code + "\n" + log);
            return log.toString();
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
        }
    }

    private static JsonObject read(Path file) throws Exception {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private static Path singleReport(Path dir, String id) throws Exception {
        try (var files = Files.list(dir)) {
            List<Path> matches = files.filter(file -> file.getFileName().toString().matches(id + "_\\d+\\.json"))
                    .toList();
            check(matches.size() == 1, "Expected one report for " + id);
            return matches.get(0);
        }
    }

    private static void checkFinished(JsonObject report, int count) {
        check(report.getAsJsonArray("execution_order").size() == count, "Execution count");
        JsonArray curve = report.getAsJsonObject("performance_metrics").getAsJsonArray("parallelism_curve");
        JsonObject last = curve.get(curve.size() - 1).getAsJsonObject();
        check(last.get("active_threads").getAsInt() == 0 && last.get("finished_nodes").getAsInt() == count,
                "Final sample");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
