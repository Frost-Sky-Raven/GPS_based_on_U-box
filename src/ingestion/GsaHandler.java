package ingestion;

/**
 * 处理 GSA 语句：2D/3D 定位模式与参与解算的卫星数量。
 */
public final class GsaHandler implements NmeaHandler
{
    @Override
    public void handle(String[] f,EpochState state)
    {
        int mode=NmeaFields.parseInt(NmeaFields.field(f,1));
        int count=0;
        for(int i=2;i<=13&&i<f.length;i++)
        {
            int prn=NmeaFields.parseInt(NmeaFields.field(f,i));
            if(prn>=1&&prn<=32)
                count++;
        }
        state.applyGsa(mode,count);
    }
}
/*
    错误：
        编译报错
    原因：
        重写方法时没有加上public
    分析：
        接口里的方法默认就是 public abstract。
        实现类重写时，访问权限不能比父类型更严格。
        不加 public 就是包私有（package-private），
        比 public 更严格，编译器拒绝报错
    解决：
        加上public
 */