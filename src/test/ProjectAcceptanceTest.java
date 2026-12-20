package test;

import ingestion.NmeaParser;
import model.GpsPoint;
import service.GpsTrackService;
import store.CsvGpsStore;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class ProjectAcceptanceTest {

    public static void main(String[] args) throws Exception {
        testParserCounts();
        testValidTrajectoryAndCsvRoundTrip();
        testInvalidTrajectory();
        System.out.println("ALL TESTS PASSED");
    }


    /** 不经过 GpsTrackService，直接测试解析器。 */
    private static void testParserCounts() throws IOException {
        check(countPoints(new NmeaParser(), data("demo.nmea")) == 120,
                "NmeaParser 解析 demo.nmea 应得到 120 个点");
        check(countPoints(new NmeaParser(), data("test-route.nmea")) == 120,
                "NmeaParser 解析 test-route.nmea 应得到 120 个点");
        check(countPoints(new NmeaParser(), data("gps.nmea")) == 0,
                "NmeaParser 解析 gps.nmea 应得到 0 个点");
    }

    /** 测试 NMEA → 内存列表 → CSV → 读回。 */
    private static void testValidTrajectoryAndCsvRoundTrip() throws IOException {
        Path temp = Files.createTempDirectory("gps-acceptance-");
        try {
            Path workingCsv = temp.resolve("working.csv");
            Path exportedCsv = temp.resolve("exported.csv");

            try (GpsTrackService service = new GpsTrackService(
                    new CsvGpsStore(workingCsv))) {

                service.loadNmea(data("demo.nmea"));

                check(service.pointCount() == 120,
                        "服务加载后应有 120 个点");
                check(Math.abs(service.distanceMeters() - 148.7) < 0.1,
                        "demo.nmea 总距离约为 148.7 m");
                check(service.durationSeconds() == 119.0,
                        "demo.nmea 时长应为 119 s");

                GpsPoint first = service.points().get(0);
                GpsPoint last = service.lastPoint();

                check(first.getUtc().equals(Instant.parse("2026-12-03T02:10:00Z")),
                        "首点 UTC 时间应为 2026-12-03T02:10:00Z");
                check(last.getUtc().equals(Instant.parse("2026-12-03T02:11:59Z")),
                        "末点 UTC 时间应为 2026-12-03T02:11:59Z");
                check(Math.abs(first.getLat() - 30.2800050) < 1e-7,
                        "首点纬度应为约 30.2800050");
                check(Math.abs(first.getLon() - 120.1500017) < 1e-7,
                        "首点经度应为约 120.1500017");

                check(countLines(workingCsv) == 121,
                        "实时写入的 CSV 应为表头 + 120 行 = 121 行");

                service.saveCsv(exportedCsv);
            }

            check(countLines(exportedCsv) == 121,
                    "导出 CSV 应为表头 + 120 行 = 121 行");

            List<GpsPoint> readBack = CsvGpsStore.read(exportedCsv);
            check(readBack.size() == 120,
                    "CsvGpsStore.read() 应读回 120 个点");

            boolean sameTimes = true;
            for (int i = 0; i < readBack.size(); i++) {
                Instant expected = Instant.parse("2026-12-03T02:10:00Z")
                        .plusSeconds(i);
                if (!readBack.get(i).getUtc().equals(expected)) {
                    sameTimes = false;
                    break;
                }
            }
            check(sameTimes, "读回后 120 个点的 UTC 时间和顺序应完全一致");

            // 用新的服务加载 CSV，验证 loadCsv()
            Path reloadedCsv = temp.resolve("reloaded-working.csv");
            try (GpsTrackService reloaded = new GpsTrackService(
                    new CsvGpsStore(reloadedCsv))) {
                reloaded.loadCsv(exportedCsv);

                check(reloaded.pointCount() == 120,
                        "loadCsv() 后应重新得到 120 个点");
                check(Math.abs(reloaded.distanceMeters() - 148.7) < 0.1,
                        "loadCsv() 后总距离仍约为 148.7 m");
                check(reloaded.durationSeconds() == 119.0,
                        "loadCsv() 后时长仍为 119 s");
            }

            // 测试圆形路线
            Path circleCsv = temp.resolve("circle.csv");
            try (GpsTrackService circle = new GpsTrackService(
                    new CsvGpsStore(circleCsv))) {
                circle.loadNmea(data("test-route.nmea"));

                check(circle.pointCount() == 120,
                        "test-route.nmea 应有 120 个点");
                check(Math.abs(circle.distanceMeters() - 249.1) < 0.1,
                        "test-route.nmea 总距离约为 249.1 m");
                check(circle.durationSeconds() == 119.0,
                        "test-route.nmea 时长为 119 s");
            }
        } finally {
            deleteTree(temp);
        }
    }

    /** 测试全部为无效定位的日志。 */
    private static void testInvalidTrajectory() throws IOException {
        Path temp = Files.createTempDirectory("gps-invalid-");
        try {
            Path csv = temp.resolve("invalid.csv");

            try (GpsTrackService service = new GpsTrackService(
                    new CsvGpsStore(csv))) {
                service.loadNmea(data("gps.nmea"));

                check(service.pointCount() == 0,
                        "gps.nmea 应得到 0 个有效点");
                check(service.points().isEmpty(),
                        "gps.nmea 的点列表应为空");
                check(service.lastPoint() == null,
                        "gps.nmea 不应有最后一点");
                check(service.distanceMeters() == 0.0,
                        "0 个有效点时总距离应为 0");
                check(service.durationSeconds() == 0.0,
                        "0 个有效点时持续时间应为 0");
            }

            check(countLines(csv) == 1,
                    "无效日志对应的 CSV 应只有表头 1 行");
            check(CsvGpsStore.read(csv).isEmpty(),
                    "读回该 CSV 应得到空列表");
        } finally {
            deleteTree(temp);
        }
    }

    // ---------- 工具方法 ----------

    private static Path data(String name) {
        return Path.of("data", name);
    }

    /** 直接调用 NmeaParser.accept() 统计返回的非 null 点数。 */
    private static int countPoints(NmeaParser parser, Path file) throws IOException {
        int count = 0;

        try (BufferedReader reader = Files.newBufferedReader(
                file, StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = reader.readLine()) != null) {
                GpsPoint point = parser.accept(line);
                if (point != null) {
                    count++;
                }
            }
        }
        return count;
    }

    private static long countLines(Path file) throws IOException {
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            return lines.count();
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FAILED: " + message);
        }
        System.out.println("PASS: " + message);
    }
}