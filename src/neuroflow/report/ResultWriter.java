package neuroflow.report;

import neuroflow.model.ComputationalGraph;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 第 4.4、4.6 节：保留每次执行的报告，同时更新工作目录中的最新快照。 */
public final class ResultWriter {
    public static final Path LATEST = Path.of("report.json");

    private ResultWriter() {}

    public static Path write(Path reportDir, PerformanceReport report) throws IOException {
        return write(reportDir, report, null);
    }

    /** 两份归档使用同一个时间戳，等它们都写好后再更新 report.json。 */
    public static Path write(Path reportDir, PerformanceReport report, ComputationalGraph graph) throws IOException {
        Path archive = archive(reportDir, report);
        Path dot = dotPath(archive);
        boolean dotWritten = false;
        try {
            if (graph != null) {
                Path temp = Files.createTempFile(reportDir, ".neuroflow-", ".tmp");
                try {
                    DotWriter.write(temp, graph, report);
                    Files.move(temp, dot);
                    dotWritten = true;
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            publishLatest(archive);
            return archive;
        } catch (IOException | RuntimeException error) {
            if (dotWritten) {
                Files.deleteIfExists(dot);
            }
            Files.deleteIfExists(archive);
            throw error;
        }
    }

    public static Path dotPath(Path archive) {
        String filename = archive.getFileName().toString();
        return archive.resolveSibling(filename.substring(0, filename.length() - ".json".length()) + ".dot");
    }

    private static Path archive(Path reportDir, PerformanceReport report) throws IOException {
        String id = report.graphId();
        // graph_id 来自输入文件，只允许它作为文件名的一部分。
        if (id.isBlank() || id.contains("/") || id.contains("\\") || id.contains(":")
                || id.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid graph_id for report filename");
        }
        Files.createDirectories(reportDir);
        Path temp = Files.createTempFile(reportDir, ".neuroflow-", ".tmp");
        try {
            report.writeTo(temp);
            for (long timestamp = System.currentTimeMillis(); ; timestamp++) {
                Path target = reportDir.resolve(id + "_" + timestamp + ".json");
                if (Files.exists(dotPath(target))) {
                    continue;
                }
                try {
                    // 不使用 REPLACE_EXISTING。同一毫秒有多次写入时保留每份结果。
                    return Files.move(temp, target);
                } catch (FileAlreadyExistsException occupied) {
                    // 重试下一个时间戳。
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void publishLatest(Path archive) throws IOException {
        // 直接复制本轮 JSON，两份报告的采样、计时和精度完全一致。
        Path temp = Files.createTempFile(LATEST.toAbsolutePath().getParent(), ".neuroflow-", ".tmp");
        try {
            Files.copy(archive, temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, LATEST, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, LATEST, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
