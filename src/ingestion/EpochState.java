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

    /** 这一秒是否收到了 GGA */
    private boolean haveGga;
}
