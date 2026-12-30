package neuroflow.report;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 第 4.6 节：每次执行生成一份独立的 JSON 报告。 */
public final class ResultWriter {
    private ResultWriter() {}

    public static Path write(Path reportDir, PerformanceReport report) throws IOException {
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
            long timestamp = System.currentTimeMillis();
            while (true) {
                Path target = reportDir.resolve(id + "_" + timestamp + ".json");
                try {
                    // 不使用 REPLACE_EXISTING。同一毫秒有多次写入时保留每份结果。
                    return Files.move(temp, target);
                } catch (FileAlreadyExistsException occupied) {
                    timestamp++;
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
