package ingestion;

import java.time.LocalDate;

/** 状态记录器 */
/*
    记录当前这一秒的状态

    GGA  时间、经纬度、质量、卫星数、HDOP、海拔、大地水准面差距
    RMC  日期、状态、经纬度、速度、航向
    GSA  2D/3D、参与解算的卫星数
    GSV  可见卫星数

    注：GGA与RMC 都读到了、并且有效时，tryEmit()才生成一个GpsPoint
 */
public final class EpochState
{
    //变量
    /** 当前 UTC 日期
     *<p>注：只从 RMC 的 ddmmyy 字段获得
     */
    /*
        LocalDate 和 Instant 都是 java.time 包里的时间类，
        但定位完全不同：LocalDate 表示"日历上的某一天"（没有时间、没有时区），
        Instant 表示"时间轴上的一个瞬间"（UTC 时间戳）。
     */
    private LocalDate data;

    /** 当前 UTC 当日秒，范围 [0, 86400);
     *<p>注：86400s=24h。
     */
    private double todSeconds=Double.NaN;

    /** 上一句时间的当日秒
     *<p>注：用来判断是否跨零点
     */
    private  double lastTod=Double.NaN;

    /** 当前这一秒的“秒键”(“当前属于第几秒”)
     *<p>注：用来判断是否要换组。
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
     *<p> 注：-1 表示还没收到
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
     *<p>注：-1 表示没收到 GSA
     */
    private int usedSats=-1;

    /** GSA 的定位模式：1=未定位，2=二维，3=三维；
     *<p>注：-1 表示没收到
     */
    private int fixMode=-1;

    //方法
    /** 新开始的一秒：清掉上一秒的临时状态 */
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

    /** 清空所有状态，准备解析新文件 */
    public void reset()
    {
        data=null;
        todSeconds=Double.NaN;
        lastTod=Double.NaN;
        lastSccondKey=Long.MIN_VALUE;
        newEpoch();
    }


}
