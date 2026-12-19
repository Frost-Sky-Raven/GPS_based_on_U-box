package ingestion;

/**
 * 工具类
 *
 * <p>方法功能：取字段、转数字、度分转十进制度；
 *
 * <p>被Handler共用
 */
//注：工具类=全是静态方法/常量、私有构造器禁止实例化、无状态的类
final class NmeaFields
{
    private NmeaFields() {}

    /**
     * 取String[] f中的第i的字段,越界返回空串
     *
     * @param f 按逗号切好的字段数组;不包含记录头，即$GPRMC等
     * @param i 字段下标
     * @return 去除首尾空白后的字段；越界返回 ""
     * */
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
    static double parseInt(String s)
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
     * */
}
