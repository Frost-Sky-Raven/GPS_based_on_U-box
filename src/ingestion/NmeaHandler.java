package ingestion;

/**
 * 一种 NMEA语句的处理策略
 * <p>每种语句（GGA/RMC/GSA/GSV）实现一个Handler。
 * Handler只负责“把自己这一句的字段写进共享的 EpochState”
 */
public interface NmeaHandler
{
    /**
     * 处理一条已经通过校验、切好字段的 NMEA 语句
     *
     * @param fields 地址之后的字段数组，允许字段为空串
     * @param state  所有语句共享的当前历元状态
     */
    void handle(String[] fields,EpochState state);
}
