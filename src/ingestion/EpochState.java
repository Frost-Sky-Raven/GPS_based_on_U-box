package ingestion;

import model.GpsPoint;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * 当前历元的聚合状态记录器。
 *
 * <p>同一秒内的 GGA、RMC、GSA、GSV 都写入同一个 EpochState，
 * 由 tryEmit() 判断信息是否齐全、有效：齐全时生成并返回一个 GpsPoint，
 * 否则返回 null。它不是线程安全的，调用方 GpsTrackService 通过同步方法串行访问。
 */
/*
    记录当前这一秒的状态

    GGA  时间、经纬度、质量、卫星数、HDOP、海拔、大地水准面差距
    RMC  日期、状态、经纬度、速度、航向
    GSA  2D/3D、参与解算的卫星数
    GSV  可见卫星数

    注：
        1.GGA与RMC都读到了、并且有效时，tryEmit()才生成一个GpsPoint;
        2.同一时间的GGA等共用同一个EpochState对象
 */
public final class EpochState
{
    //变量
    /** 1秒=1e9纳秒 */
    private static final int NANOS_PER_SECOND=1000000000;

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
     *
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
     *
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
     * @return 时间合法并已更新状态时返回 true；格式或范围非法时返回 false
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
        }
        catch(RuntimeException ignored)
        {
            /*
            时间字段坏了就保持上一次的值,而不是退出程序
            注：保存上一次的值：
                一旦Integer.parseInt() 或 Double.parseDouble() 抛异常，
                lastTod、todSeconds、lastSecondKey仍然保留之前成功解析的值
             */
            return false;
        }
    }

    /**
     * 解析 RMC 的日期字段 ddmmyy
     *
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
        }
        catch (RuntimeException ignore)
        {
            return false;
            //日期坏了不影响经纬度，只是暂时生成不了带 UTC 的点
        }
    }

    /**
     * 写入 GGA 的字段
     *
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
     * 写入 RMC 的字段
     *
     * @param valid      RMC 状态是否为 A
     * @param lat        RMC 纬度(GGA 没给坐标时作为备份)
     * @param lon        RMC 经度(同理)
     * @param speedMps   已经换算成 m/s 的速度
     * @param courseDeg  航向（度）
     */
    public void applyRmc(boolean valid,double lat,double lon,
                         double speedMps,double courseDeg)
    {
        rmcValid=valid;
        //如果这一秒 GGA 没有给经度或纬度，并且传入的RMC经纬度都不为空，就用 RMC 的经纬度
        if(!Double.isNaN(lat)&&!Double.isNaN(lon)
                &&(Double.isNaN(this.lat)||Double.isNaN(this.lon)))
        {
            this.lat=lat;
            this.lon=lon;
        }
        if(!Double.isNaN(speedMps))
        {
            this.speedMps=speedMps;
        }
        if(!Double.isNaN(courseDeg))
        {
            this.courseDeg=courseDeg;
        }
        haveRmc=true;
    }

    /**
     * 写入 GSA 的字段
     *
     * @param fixMode   1=未定位，2=二维，3=三维
     * @param usedSats  参与解算的卫星数
     */
    public void applyGsa(int fixMode,int usedSats)
    {
        if(fixMode!=Integer.MIN_VALUE)
        {
            this.fixMode=fixMode;
        }
        if(usedSats>0)
        {
            this.usedSats=usedSats;
        }
    }

    /**
     * 写入 GSV 的可见卫星数
     *
     * @param inView 可见卫星数
     */
    public void applyGsv(int inView)
    {
        if(inView!=Integer.MIN_VALUE)
        {
            gsvInView=inView;
        }
    }

    /**
     * 如果当前状态的 GGA、RMC 都齐了，就生成轨迹点。
     *
     * <p>只生成一次，之后同一秒再来 GGA/RMC 也不会重复生成。
     *
     * @return 条件满足时返回新生成的 GpsPoint；未收到完整、有效的定位信息时返回 null
     */
      public GpsPoint tryEmit()
      {
          //提交过||无GGA||无RMC
          if(isemitted||!haveGga||!haveRmc)
              return null;
          //无日期||RMC定位无效||GGA定位无效
          if(date==null||!rmcValid||quality<=0)
              return null;
          //经纬度至少有一个为空
          if(Double.isNaN(lat)||Double.isNaN(lon))
              return null;

          /*
            先计算整数秒wholeSeconds,
            再用(todSeconds-wholeSeconds)*1000000000.0计算纳秒，*1e9可以减少误差，
            由于round会让<1s的值近似到1s，
            所以nanos要先和1s（即1e9）比较，
            大于则要nanos-1e9，再wholeSeconds进一。
            注：1s=1e9ns。
           */
          long wholeSeconds=(long)Math.floor(todSeconds);
          int nanos=(int)Math.round((todSeconds-wholeSeconds)*NANOS_PER_SECOND);
          if(nanos>=NANOS_PER_SECOND)
          {
              wholeSeconds++;
              nanos-=NANOS_PER_SECOND;
          }

          /*
            目的：
                把「日期 + 当天秒数 + 纳秒」组合成一个完整的 UTC Instant

             1. date.atStartOfDay():        当天 00:00:00 的 LocalDateTime
             2. .toInstant(ZoneOffset.UTC): 把LocalDateTime解释为 UTC 时间，得到 Instant
             3. .plusSeconds(wholeSeconds): 加上当天的整秒数
             4. .plusNanos(nanos):          加上纳秒

             注：
                LocalDateTime 和 Instant 都是不可变对象，
                每次 plusSeconds、plusNanos 都会返回一个新对象，
                不会修改原对象。所以可以这样链式调用：
           */
          Instant utc=date.atStartOfDay().toInstant(ZoneOffset.UTC)
                  .plusSeconds(wholeSeconds)
                  .plusNanos(nanos);

          //计算椭球高（椭球高 h = 海拔 H + 大地水准面差距 N）
          double msl=altMsl;
          double height=Double.NaN;
          if(!Double.isNaN(msl)&&!Double.isNaN(geoidSep))
          {
              height=msl+geoidSep;
          }

          //给 GpsPoint 确定两个值：定位类型和卫星数量
          int fix=(fixMode==2||fixMode==3)?fixMode:3;
          int sats=usedSats>=0?usedSats:(numSats>=0?numSats:Math.max(gsvInView,0));

          //通过校验后，创建一个不可变的轨迹点对象
          GpsPoint point=new GpsPoint(utc,lat,lon,height,msl,fix,sats,
                  hdop,speedMps,courseDeg,"NMEA");
          isemitted=true;
          return point;
      }
}
