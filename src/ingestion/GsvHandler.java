package ingestion;

/**
 * 处理 GSV 语句：只记“可见卫星数”，用于 GGA 没给卫星数时兜底。
 */
public final class GsvHandler implements NmeaHandler
{
    @Override
    public void handle(String[] f,EpochState state)
    {
        int inView=NmeaFields.parseInt(NmeaFields.field(f,2));
        state.applyGsv(inView);
    }
}

/*
    错误：
        parseInt报错（inview需要int,却提供了double）
    原因：
        写parseInt时是复制的parseDouble再改，没有修改返回值类型
    解决：
        把错误的double改成int
 */