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