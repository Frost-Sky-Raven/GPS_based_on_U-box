package store;

import model.GpsPoint;

import java.io.IOException;
import java.util.List;

/**
 * 轨迹存储接口：规定“保存一个点、读出全部点、清空、关闭”这四种能力。
 *
 * <p>服务层只依赖本接口，不直接依赖 CSV、数据库等具体实现；
 * 当前实现是 {@link CsvGpsStore}。
 */
/*
    1.AutoCloseable 只描述一种通用能力：这个对象使用完后可以调用 close() 释放资源。
    2.用 try-with-resources 创建的资源，会在离开 try 块时自动调用 close() 释放资源，
      不是等进程退出才调用。
    3.基本语法:
            try (资源声明) {
                // 使用资源
            } catch (异常类型 变量名) {
                // 可选：处理异常
            } finally {
                // 可选：其他清理
            }
 */
public interface GpsStore extends AutoCloseable
{
    /**
     * 追加一个轨迹点
     *
     * @param point 要保存的点
     * @throws IOException 写文件失败
     */
    void append(GpsPoint point) throws IOException;

    /**
     * 读取存储里的全部点
     *
     * @return 按保存顺序排列的点；没有数据时返回空列表
     * @throws IOException 读文件失败或格式不对
     */
    List<GpsPoint> readAll()throws IOException;

    /**
     * 清空存储，准备开始新的记录
     *
     * @throws IOException 清空失败
     */
    void clear() throws IOException;

    /** 关闭底层文件 */
    @Override
    void close() throws IOException;

}
