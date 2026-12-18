package ingestion;

import java.time.LocalDate;

/** 状态记录器 */
/*
    记录当前这一秒的状态

    GGA  时间、经纬度、质量、卫星数、HDOP、海拔、大地水准面差距
    RMC  日期、状态、经纬度、速度、航向
    GSA  2D/3D、参与解算的卫星数
    GSV  可见卫星数

    注：
        1.GGA与RMC 都读到了、并且有效时，tryEmit()才生成一个GpsPoint;
        2.同一时间的GGA等共用同一个EpochState对象
 */
public final class EpochState
{
    //变量
    /** 当前 UTC 日期
     *
     * <p>注：只从 RMC 的 ddmmyy 字段获得
     *
     */
    /*
        LocalDate 和 Instant 都是 java.time 包里的时间类，
        但定位完全不同：LocalDate 表示"日历上的某一天"（没有时间、没有时区），
        Instant 表示"时间轴上的一个瞬间"（UTC 时间戳）。
     */
    private LocalDate date;

    /** 当前 UTC 当日秒，范围 [0, 86400);
     *
     * <p>注：86400s=24h。
     *
     */
    private double todSeconds=Double.NaN;

    /** 上一句时间的当日秒
     *
     * <p>注：用来判断是否跨零点
     *
     */
    private  double lastTod=Double.NaN;

    /** 当前这一秒的“秒键”(“当前属于第几秒”)
     *
     * <p>注：用来判断是否要换组。
     *
     */
    private long lastSccondKey=Long.MIN_VALUE;

    /** 这一秒是否已经生成过点，避免重复生成 */
    private boolean isemitted;

    /** 当前的纬度（十进制度） */
    private  double lat=Double.NaN;

    /** 当前的经度（十进制度） */
    private double lon=Double.NaN;

    //GGA
    /** 这一秒是否收到了 GGA */
    private boolean haveGga;

    /** GGA 定位质量：0=无效，1=单点，2=差分，4=RTK...；
     *
     * <p>注：-1 表示还没收到
     *
     */
    private int quality=-1;

    /** GGA 的卫星数 */
    private int numSats=-1;

    /** GGA 的 HDOP */
    private double hdop=Double.NaN;

    /** GGA 的海拔（平均海平面 MSL） */
    private double altMsl=Double.NaN;

    /** GGA 的大地水准面差距 */
    private double geoidSep=Double.NaN;

    //RMC
    /** 这一秒是否收到了 RMC */
    private  boolean haveRmc;

    /** RMC 的定位状态是否为 A（有效） */
    private boolean  rmcValid;

    /** RMC 的速度(m/s) */
    private  double speedMps=Double.NaN;

    /** RMC 的航向（度） */
    private double courseDeg=Double.NaN;

    //GSV
    /** GSV 的可见卫星数。 */
    private int gsvInView=-1;

    //GSA
    /** GSA 里参与解算的卫星数；
     *
     * <p>注：-1 表示没收到 GSA
     *
     */
    private int usedSats=-1;

    /** GSA 的定位模式：1=未定位，2=二维，3=三维；
     *
     * <p>注：-1 表示没收到
     *
     */
    private int fixMode=-1;

    //方法
    /** 新开始的一秒：清掉上一秒的临时状态
     * <p>注：只结束当前这一秒，开始下一秒，但保留日期和上一秒时间用于连续判断
     */
    private void newEpoch()
    {
        haveGga=false;
        haveRmc=false;
        isemitted=false;
        rmcValid=false;
        quality=-1;
        numSats=-1;
        usedSats=-1;
        fixMode=-1;
        hdop=Double.NaN;
        altMsl=Double.NaN;
        geoidSep=Double.NaN;
        speedMps=Double.NaN;
        courseDeg=Double.NaN;
        lat=Double.NaN;
        lon=Double.NaN;
        gsvInView=-1;
    }

    /** 清空所有状态，准备解析新文件
     * <p>注：结束整个文件/整个解析过程，所有状态清零
     */
    public void reset()
    {
        date=null;
        todSeconds=Double.NaN;
        lastTod=Double.NaN;
        lastSccondKey=Long.MIN_VALUE;
        newEpoch();
    }

    /**
     *解析当前时间字段 hhmmss.ss
     *
     * <p>如果时间比上一句小很多，就认为跨过了零点，把日期加一天
     *
     * <p>注：tod < lastTod - 43200，表示:
     *
     * <p>当前时间比上一句时间倒退了超过 12 小时。这种情况通常不是时间出错，而是跨过了午夜零点。
     *
     * @param hhmmss NMEA 时间字段
     * */
    /*
        问题:
            在用随机生成的nmea数据测试时发现，在处理跨零点的数据后，午夜零点之后生成的点，时间戳会退回前一天，导致时间不连续。
        原因：
            GGA 的 hhmmss.ss 只有“当天的时分秒”，没有日期。
            要把时间换算成完整的 Instant，还缺日期。
            日期来自 RMC，但处理过程中可能遇到 GGA 先到、RMC 后到，或者 RMC 没有及时提供新日期。
            因此程序需要自己判断：今天的 00:00:00 和昨天的 23:59:59 到底是不是连续的两秒。
        修复：
            加入下面的判断语句：
            if(!Double.isNaN(lastTod)&&tod<lastTod-43200)
            {
                if(data!=null)
                    data=data.plusDays(1);
            }
     */
    public boolean setTime(String hhmmss)
    {
        if(hhmmss.length()<6)
            return false;
        try
        {
            int h=Integer.parseInt(hhmmss.substring(0,2));
            int m=Integer.parseInt(hhmmss.substring(2,4));
            double sec=Double.parseDouble(hhmmss.substring(4));
            if(h>23||m>59||sec>59)
                return false;
            double tod=h*3600.0+m*60.0+sec;
            //判断lastTod是否为空&&当前时间比上一句时间是否倒退了超过 12 小时
            if(!Double.isNaN(lastTod)&&tod<lastTod-43200)
            {
                //date是否为空
                if(date!=null)
                    //日期加一天
                    date=date.plusDays(1);
            }
            lastTod=tod;
            todSeconds=tod;
            //向下取整得到整秒，用于判断是否进入新的一秒
            long key=(long)Math.floor(tod);
            if(key!=lastSccondKey)
            {
                lastSccondKey=key;
                newEpoch();
            }
            return true;
        }catch(RuntimeException ignored)
        {
            //时间字段坏了就保持上一次的值,而不是退出程序
            return false;
        }
    }

    /**
     * 解析 RMC 的日期字段 ddmmyy
     * @param ddmmyy NMEA 日期字段，例如 171226
     */
    public boolean setDate(String ddmmyy)
    {
        if(ddmmyy.length()<6)
            return false;
        try
        {
            int day=Integer.parseInt(ddmmyy.substring(0,2));
            int month=Integer.parseInt(ddmmyy.substring(2,4));
            int yy=Integer.parseInt(ddmmyy.substring(4));
            /*
                NMEA只给两位年份,因此世纪需要自己处理。这里选用80为界，可以表示1980~2079这一百年。
                因为1983年，NMEA制定了NMEA-0183标准。
             */
            int year=yy>=80?1900+yy:2000+yy;
            //创建一个表示指定日期的LocalDate对象
            date=LocalDate.of(year,month,day);
            return true;
        }catch (RuntimeException ignore)
        {
            return false;
            //日期坏了不影响经纬度，只是暂时生成不了带 UTC 的点
        }
    }

    /**
     * 写入 GGA 的字段
     * <p>空字段或解析失败的值不会覆盖上一次的旧值；
     * <p>是否生成点由tryEmit()统一判断
     * @param lat       GGA纬度
     * @param lon       GGA经度
     * @param quality   GGA定位质量
     * @param numSats   GGA的卫星数
     * @param hdop      GGA的HDOP
     * @param altMsl    GGA的海拔
     * @param geoidSep  GGA的大地水准面差距
     */
    public void applyGga(double lat,double lon,int quality,int numSats,
                         double hdop,double altMsl,double geoidSep)
    {
        if(!Double.isNaN(lat)&&!Double.isNaN(lon))
        {
            this.lat=lat;
            this.lon=lon;
        }
        if(quality!=Integer.MIN_VALUE)
        {
            this.quality=quality;
        }
        if(numSats!=Integer.MIN_VALUE)
        {
            this.numSats=numSats;
        }
        if(!Double.isNaN(hdop))
        {
            this.hdop=hdop;
        }
        if(!Double.isNaN(altMsl))
        {
            this.altMsl=altMsl;
        }
        if(!Double.isNaN(geoidSep))
        {
            this.geoidSep=geoidSep;
        }
        haveGga=true;
    }
    /**
     * 写入 RMC 的字段。
     *
     * @param valid      RMC 状态是否为 A
     * @param lat        RMC 纬度(GGA 没给坐标时作为备份)
     * @param lon        RMC 经度(同理)
     * @param speedMps   已经换算成 m/s 的速度
     * @param courseDeg  方向（度）
     */

}
