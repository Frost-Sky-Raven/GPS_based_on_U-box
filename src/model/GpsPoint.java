package model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * 一个已经解析好的 GPS 轨迹点（不可变数据模型）。
 *
 * <p>GpsPoint 只保存结果，不负责解析 NMEA、不负责写 CSV：
 * 解析由 {@link ingestion.NmeaParser} 和 {@code EpochState} 完成，
 * 存储由 {@code CsvGpsStore} 完成，显示由 {@code ui.MapView} 和
 * {@code ui.TrackPlaybackChart} 使用。
 *
 * <p>所有字段都是 private final，构造后不再修改；长度单位为米，速度为 m/s，
 * 经纬度和航向单位为度，未知数值用 Double.NaN 表示。
 */
public class GpsPoint
{

    /*
        DateTimeFormatter：java.time的日期格式化类
        ofPattern("uuuu-MM-dd HH:mm:ss.SSS")：按模式创建格式化器
        withZone(ZoneOffset.UTC)：绑定UTC时区，返回新对象
    */
    /** UTC时间格式化器(DateTimeFormatter的静态常量类型) */
    public static final DateTimeFormatter UTC_FORMAT=
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    /*
        DateTimeFormatter：java.time的日期格式化类
        ofPattern("uuuu-MM-dd HH:mm:ss.SSS")：按模式创建格式化器
        withZone(ZoneId.of("Asia/Shanghai"))：绑定北京时间，返回新对象
        注：Asia/Shanghai覆盖的就是整个中国标准时间（UTC+8），IANA的时区库中北京没有单独条目。
    */
    /** 北京时间格式化器(DateTimeFormatter的静态常量类型) */
    public static final DateTimeFormatter BEI_JING_FORMAT=
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS").withZone(ZoneId.of("Asia/Shanghai"));

    /** UTC 时刻 */
    private final Instant utc;

    /** 纬度，十进制，北纬为正 */
    private  final double lat;

    /** 经度，十进制，东经为正 */
    private  final double lon;

    /** 椭球高，单位米，未知为NaN */
    private  final double heightM;
    //注：椭球高是 GNSS 内部的三维高度，海拔是给人看的高度；地图只用经纬度，自算定位和误差比较才真正用到椭球高。

    /** 海拔，单位米，未知为NaN */
    private final double mslM;

    /** 定位类型：1=无定位，2=二维，3=三维 */
    private final int fixType;

    /** 卫星数量 */
    private final int satellites;

    /** 水平精度因子 HDOP，未知为 NaN */
    private final double hdop;

    /** 地面速度，单位 m/s，未知为 NaN */
    private final double speedMps;

    /** 航向，单位度，真北为 0、顺时针增大，未知为 NaN */
    private final double courseDeg;

    /** 数据来源，例如 NMEA、SERIAL、CSV */
    private final String source;

    //构造方法
    /**
     * 创建一个轨迹点
     *
     * @param utc        UTC 时刻
     * @param lat        纬度（度）
     * @param lon        经度（度）
     * @param heightM    椭球高(米)
     * @param mslM       海拔（米）
     * @param fixType    定位类型：1/2/3
     * @param satellites 卫星数量
     * @param hdop       水平精度因子
     * @param speedMps   速度（m/s）
     * @param courseDeg  航向（度）
     * @param source     数据来源
     */
    public GpsPoint(Instant utc,double lat,double lon,double heightM,double mslM,int fixType,
                    int satellites,double hdop,double speedMps,double courseDeg,String source)
    {
        this.utc=utc;
        this.lat=lat;
        this.lon=lon;
        this.heightM=heightM;
        this.mslM=mslM;
        this.fixType=fixType;
        this.satellites=satellites;
        this.hdop=hdop;
        this.speedMps=speedMps;
        this.courseDeg=courseDeg;
        this.source=source;
    }

    //访问器
    /** @return UTC 时刻 */
    public Instant getUtc()
    {
        return utc;
    }
    /** @return 纬度（十进制度，北纬为正） */
    public double getLat()
    {
        return lat;
    }
    /** @return 经度（十进制度，东经为正） */
    public double getLon()
    {
        return lon;
    }
    /** @return 椭球高（米），未知为 NaN */
    public double getHeightM()
    {
        return heightM;
    }
    /** @return 海拔（相对平均海平面，米），未知为 NaN */
    public double getMslM()
    {
        return mslM;
    }
    /** @return 定位类型：1=未定位，2=2D，3=3D */
    public int getFixType()
    {
        return fixType;
    }
    /** @return 卫星数量 */
    public int getSatellites()
    {
        return  satellites;
    }
    /** @return 水平精度因子 HDOP，未知为 NaN */
    public double getHdop()
    {
        return hdop;
    }
    /** @return 地面速度（m/s），未知为 NaN */
    public double getSpeedMps()
    {
        return  speedMps;
    }
    /** @return 航向（度，真北为 0、顺时针增大），未知为 NaN */
    public  double getCourseDeg()
    {
        return courseDeg;
    }
    /** @return 数据来源，例如 "NMEA" */
    public String getSource()
    {
        return source;
    }

    //检查是否是有效定位
    /** @return 定位类型大于等于 2 且经纬度都已知时返回 true */
    public boolean hasFix()
    {
        return fixType>=2&&!Double.isNaN(lat)&&!Double.isNaN(lon);
    }

    //映射定位类型
    /** @return 定位类型的中文显示文本："2D"、"3D" 或 "未定位" */
    public String fixName()
    {
        return switch (fixType)
        {
            case 2 ->"2D";
            case 3->"3D";
            default ->"未定位";
        };
    }

    //返回UTC时间String文本
    /** @return UTC 时间的可读文本 */
    public String utcText()
    {
        return UTC_FORMAT.format(utc);
    }

    //返回北京时间String文本
    /** @return 同一时刻对应的北京时间可读文本 */
    public String beijingText()
    {
        return BEI_JING_FORMAT.format(utc);
    }

    /** @return 适合打印的简短轨迹点文本 */
    @Override
    public String toString()
    {
        return String.format("%s %.7f,%.7f %s",utc,lat,lon,fixName());
    }
}
