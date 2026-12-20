package model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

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
    public Instant getUtc()
    {
        return utc;
    }
    public double getLat()
    {
        return lat;
    }
    public double getLon()
    {
        return lon;
    }
    public double getHeightM()
    {
        return heightM;
    }
    public double getMslM()
    {
        return mslM;
    }
    public int getFixType()
    {
        return fixType;
    }
    public int getSatellites()
    {
        return  satellites;
    }
    public double getHdop()
    {
        return hdop;
    }
    public double getSpeedMps()
    {
        return  speedMps;
    }
    public  double getCourseDeg()
    {
        return courseDeg;
    }
    public String getSource()
    {
        return source;
    }

    //检查是否是有效定位
    public boolean hasFix()
    {
        return fixType>=2&&!Double.isNaN(lat)&&!Double.isNaN(lon);
    }

    //映射定位类型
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
    public String utcText()
    {
        return UTC_FORMAT.format(utc);
    }

    //返回北京时间String文本
    public String beijingText()
    {
        return BEI_JING_FORMAT.format(utc);
    }

    @Override
    public String toString()
    {
        return String.format("%s %.7f,%.7f %s",utc,lat,lon,fixName());
    }
}
