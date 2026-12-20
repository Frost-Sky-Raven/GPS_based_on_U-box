package ingestion;

/**
 * 处理 RMC 语句：日期、状态、经纬度、速度、航向。
 */
public final class RmcHandler implements NmeaHandler
{
    /**
     * 解析一条 RMC 语句的字段并写入当前历元状态。
     *
     * @param f     RMC 地址之后的字段数组
     * @param state 当前共享的 EpochState
     */
    @Override
    public void handle(String[] f, EpochState state)
    {
        if(!state.setTime(NmeaFields.field(f,0)))
            return;
        if(!state.setDate(NmeaFields.field(f,8)))
            return;
        boolean valid="A".equalsIgnoreCase(NmeaFields.field(f,1));
        double lat=NmeaFields.parseDmm(
                NmeaFields.field(f,2),NmeaFields.field(f,3),true);
        double lon=NmeaFields.parseDmm(
                NmeaFields.field(f,4),NmeaFields.field(f,5),false);

        /*
            knots:地面速率（单位：节）
            注：1 节 = 1 海里/小时 = 1852 米 / 3600 秒 ≈ 0.514444 m/s
         */
        double knots=NmeaFields.parseDouble(NmeaFields.field(f,6));
        double speedMps=Double.isNaN(knots)?Double.NaN:knots*0.514444444;
        double courseDeg=NmeaFields.parseDouble(NmeaFields.field(f,7));
        state.applyRmc(valid,lat,lon,speedMps,courseDeg);
    }
}
