package ingestion;

/**
 * NMEA 字段解析工具类（仅包内使用）。
 *
 * <p>提供的方法包括：安全取字段、字符串转数字、度分格式转十进制度。
 * 所有方法都是无状态的静态方法，被各个 Handler 共用。
 *
 * <p>本类不保存历元状态，也不负责校验和或生成 GpsPoint。
 */
//注：工具类=全是静态方法/常量、私有构造器禁止实例化、无状态的类
final class NmeaFields
{
    /** 工具类不需要实例，私有构造器禁止外部 new NmeaFields()。 */
    private NmeaFields() {}

    /**
     * 取String[] f中的第i的字段,越界返回空串
     *
     * @param f 按逗号切好的字段数组;不包含记录头(地址)，即$GPRMC等
     * @param i 字段下标
     * @return 去除首尾空白后的字段；越界返回 ""
     */
    //注：这里的f为String[]，所以通过属性length获得长度(不是方法length())
    static String field(String[] f,int i)
    {
        return i>=0&&i<f.length?f[i].trim():"";
    }

    /** 解析double
     *
     * @return 成功则返回double数据，反之返回NaN
     */
    static double parseDouble(String s)
    {
        if(s==null||s.isEmpty())
            return Double.NaN;
        try
        {
            return Double.parseDouble(s);
        }
        catch (NumberFormatException e)
        {
            return Double.NaN;
        }
    }

    /** 解析int
     *
     * @return 成功则返回int数据，反之返回Integer.MIN_VALUE
     */
    static int parseInt(String s)
    {
        if(s==null||s.isEmpty())
            return Integer.MIN_VALUE;
        try
        {
            return Integer.parseInt(s);
        }
        catch (NumberFormatException e)
        {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * 度分格式转十进制度
     *
     * <p>例：3016.8003表示30°16.8003′;
     *
     * @param value         原始字段
     * @param hemisphere    半球(N/S或E/W)
     * @param isLatitude    true=纬度，false=经度
     * */
    static double parseDmm(String value,String hemisphere,boolean isLatitude)
    {
        if(value==null||value.isEmpty())
            return Double.NaN;

        //注：这里调用的是自己写的parseDouble
        double v=parseDouble(value);
        if(Double.isNaN(v))
            return Double.NaN;

        //deg->度：min->分;decimal->转换后的无符号十进制度
        int deg=(int)(v/100.0);
        double min=v-deg*100.0;
        if(min<0||min>60)
            return Double.NaN;
        double decimal=deg+min/60.0;

        //确定符号（正或负）
        String h=hemisphere==null?"":hemisphere.trim().toUpperCase();
        if(isLatitude)
        {
            /*
                1.equals()判断h是否是“S”（比较内容）
                  注：用“=”才是比较引用
                2.在!"S".equals(h)基础上，
                  !h.isEmpty()&&!"N".equals(h)表示非法输入。
                  （半球字段既不是空串，也不是N，也不是S，因此判定为非法输入）
             */
            if("S".equals(h))
                decimal=-decimal;
            else if(!h.isEmpty()&&!"N".equals(h))
                return Double.NaN;
        }
        else
        {
            if("W".equals(h))
            {
                decimal=-decimal;
            }
            else if(!h.isEmpty()&&!"E".equals(h))
                return Double.NaN;
        }
        return decimal;
    }
}
