package ingestion;

import model.GpsPoint;

import java.util.Map;

/**
 * NMEA 解析器：把一行 NMEA 语句变成 {@link GpsPoint}。
 *
 * <p>本类只做协议层的事情：
 * <ol>
 *   <li>找出行首的 '$'，检查 XOR 校验和；</li>
 *   <li>切字段，取 talker 后面的语句类型；</li>
 *   <li>按类型查表，把字段交给对应的 {@link NmeaHandler}；</li>
 *   <li>问共享的 {@link EpochState}：这一秒的 GGA 和 RMC 都齐了吗？</li>
 * </ol>
 *
 * <p>以 {@code $GNGGA} 为例：前两个字符 GN 是 talker（多系统组合），
 * 后三个字符 GGA 才是语句类型。因此 GNGGA、GPGGA、GBGGA 都进同一个
 * {@link GgaHandler}。
 */
public class NmeaParser
{
    /** 语句类型 → 处理策略（要扩充则需要手动在这里添加） */
    //Map.of(k1,v1(,k2,v2,.....,k10,v10)):快速创建一个不可变的Map（最多10对）
    private final Map<String,NmeaHandler> handlers= Map.of(
            "GGA",new GgaHandler(),
            "RMC",new RmcHandler(),
            "GSA",new GsaHandler(),
            "GSV",new GsvHandler()
    );

    /** 所有语句共享的当前历元状态 */
    private final EpochState state=new EpochState();

    /**
     * 检查 NMEA 校验和
     *
     * @param line 从$开始的字符串
     * @return 没有 "*校验和" 时返回 true；有则要求异或结果一致
     */
    private static boolean checksumOK(String line)
    {
        int star=line.indexOf('*');
        if(star<0)
            return true;

        //判断传入的语句是否不完整/被截断导致校验值缺失
        if(star+3!=line.length())
            return false;
        int calc=0;
        for(int i=1;i<star;i++)
            calc^=line.charAt(i);
        calc%=65536;
        try
        {
            //这把句子中 * 后面的两位十六进制校验和转换成整数：
            int checksum=Integer.parseInt(line.substring(star+1,star+3),16);
            return checksum==calc;
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }

    /**
     * 喂入一行 NMEA。
     *
     * @param rawLine 原始行
     * @return 如果这一行刚好补全了当前历元，返回一个新点；否则返回 null
     */
    public GpsPoint accept(String rawLine)
    {
        if(rawLine==null)
            return null;
        String line=rawLine.trim();

        /*
            为了简化，所以这里只采用NMEA数据，而忽略了UBX协议的二进制数据。
            同时，为了防止串口噪声，这里采用先找到标识符'$'再解析
            注：indexOf找到第一个符合的位置的下标，没找到返回-1
         */
        int dollar=line.indexOf('$');
        if(dollar<0)
            return null;
        line=line.substring(dollar).trim();
        if(!checksumOK(line))
            return null;

        // body:去掉 "$" 和 "*CS"后的line，即 "GNGGA,120000.00,..."
        int star=line.indexOf('*');
        String body=star>=0?line.substring(1,star):line.substring(1);

        /*
        作用：
        把字符串 body 按逗号切分成数组；
        注意第二个参数:
        0（或不传）	    丢弃末尾的空字符串
        -1	            保留所有空字符串，包括末尾的
        > 0	            最多切成 limit 段，最后一段包含剩余内容
        (由于再NMEA中空字符串很常见，为了防止位置的错误映射，这里传参-1)
         */
        String[] parts=body.split(",",-1);
        String address=parts[0];
        if(address.length()<5)
            return null;

        // 地址前 2 位是 talker（GN/GP/GL...），后面才是语句类型
        String type=address.substring(2);

        /*
            作用：新建一个数组，把 parts 中除地址以外的字段复制进去，得到交给 Handler 的 fields
            目的：主要是为了让 Handler 取字段更整齐，避免每个下标都偏移一位
            可替换选项：让各个Handler中所有字段的索引+1即可
            例子：NmeaFields.field(f, 0)-->NmeaFields.field(f, 1)
         */
        String[] fields=new String[parts.length-1];
        System.arraycopy(parts,1,fields,0,fields.length);

        /*
            作用：用语句类型 type 去 handlers 映射中查找并取出对应的处理器对象。
            注：
            实际对象可以不同，变量类型统一
            因为这些对象（handlers里的）都实现了 NmeaHandler 接口，所以都可以赋给 NmeaHandler 类型的变量。
         */
        NmeaHandler handler=handlers.get(type);
        if(handler!=null)
            handler.handle(fields,state);
        return state.tryEmit();
    }

    /** 清空所有状态，准备解析新文件。 */
    public void reset()
    {
        state.reset();
    }
}
