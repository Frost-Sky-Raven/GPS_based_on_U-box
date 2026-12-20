package test;

import ingestion.NmeaParser;
import model.GpsPoint;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 本类只用于测试NmeaParser是否能从nmea文件中正确解析出GpsPoint */
public class NmeaParserTest {
    /**
     * 读取 data/demo.nmea 并逐行交给 NmeaParser.accept()，打印有效点数量和首尾点。
     *
     * <p>预期输出 points=120；该测试不启动 JavaFX，也不写 CSV。
     *
     * @param args 未使用
     * @throws IOException 读取文件失败
     */
    public static void main(String[] args) throws IOException {
        Path file = Path.of("data", "demo.nmea");
        NmeaParser parser = new NmeaParser();

        int count = 0;
        GpsPoint first = null;
        GpsPoint last = null;

        try (BufferedReader reader = Files.newBufferedReader(
                file, StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = reader.readLine()) != null) {
                GpsPoint point = parser.accept(line);
                if (point != null) {
                    if (first == null) {
                        first = point;
                    }
                    last = point;
                    count++;
                }
            }
        }

        System.out.println("points=" + count);
        System.out.println("first=" + first);
        System.out.println("last=" + last);
    }
}
