package ingestion;

/**
 * 处理 GGA 语句：时间、经纬度、质量、卫星数、HDOP、海拔、大地水准面差距
 */
public final class GgaHandler implements NmeaHandler
{
    /**
     * 解析一条 GGA 语句的字段并写入当前历元状态。
     *
     * @param f     GGA 地址之后的字段数组
     * @param state 当前共享的 EpochState
     */
    @Override
    public void handle(String[] f, EpochState state)
    {
        /*
        解析时间字段并写入状态，
        如果写入失败则抛弃不写入，来保存上一次的值
        即：
            直接结束当前 handler 的 handle()，避免把坏时间对应的数据写进当前历元。
         */
        if(!state.setTime(NmeaFields.field(f,0)))
            return;
        double lat=NmeaFields.parseDmm(
                NmeaFields.field(f,1),NmeaFields.field(f,2),true);
        double lon=NmeaFields.parseDmm(
                NmeaFields.field(f,3),NmeaFields.field(f,4),false);
        int quality=NmeaFields.parseInt(NmeaFields.field(f,5));
        int numSats=NmeaFields.parseInt(NmeaFields.field(f,6));
        double hdop=NmeaFields.parseDouble(NmeaFields.field(f,7));
        double altMsl=NmeaFields.parseDouble(NmeaFields.field(f,8));
        double geoidSep=NmeaFields.parseDouble(NmeaFields.field(f,10));
        state.applyGga(lat,lon,quality,numSats,hdop,altMsl,geoidSep);
    }
}
