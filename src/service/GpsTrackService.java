package service;

import ingestion.NmeaParser;
import model.GpsPoint;
import store.CsvGpsStore;
import store.GpsStore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 轨迹服务：把“收点、判断有效、存 CSV、提供点集”集中在这里。
 *
 * <p>只负责把解析出来的有效点放进列表并保存。
 */
public class GpsTrackService implements AutoCloseable
{
    /*
        final作用：
            这些字段所引用的对象在创建后不能再被改成指向别的对象。
            final 约束的是引用变量，不是引用对象内部的内容。
     */
    /** NMEA 解析器；负责把多句 NMEA 合成一个点 */
    private final NmeaParser parser=new NmeaParser();

    /** 存储实现；默认是 CSV
     * <p>体现多态性(见close())
     */
    private final GpsStore store;

    /** 已经收到的有效轨迹点（按时间顺序） */
    private final List<GpsPoint> points= new ArrayList<>();

    /**
     * 创建服务。
     *
     * @param store 轨迹存储（不能为 null）
     * @throws IllegalArgumentException store 为 null 时
     */
    public GpsTrackService(GpsStore store)
    {
        if(store==null)
            throw new IllegalArgumentException("store 不能为 null");
        this.store=store;
    }


    /** 新点监听器：界面可以用来实时刷新。 */
    /*
        功能：
          保存新轨迹点的监听器列表。
          每个元素都是一个接收 GpsPoint、没有返回值的回调函数。
          服务每生成一个有效点，就遍历列表调用 accept(point)；
          界面可通过 addListener() 注册回调，实现地图和轨迹图的实时刷新。
          final 只保证列表对象不被替换，仍可通过 add() 添加监听器。

        注：
           Consumer<T> 可以理解成：给我一个 T → 我执行动作 → 不返回结果
           用 lambda 创建一个 Consumer，再通过accept方法（被lambda表达式重写）调用
           例：
              创建：Consumer<String> printer = text -> System.out.println(text);
              调用：printer.accept("hello");
              输出：hello
     */
    private final List<Consumer<GpsPoint>> listeners=new ArrayList<>();

    /**
     * 注册“收到新点”的回调。
     *
     * <p>回调是在调用 acceptLine 的线程里执行的；如果从串口线程调用，
     * 界面代码要用 Platform.runLater 切回 JavaFX 线程。
     *
     * @param listener 回调
     */
    public synchronized void addListener(Consumer<GpsPoint> listener)
    {
        listeners.add(listener);
    }


    /**
     * 喂入一行 NMEA。
     *
     * @param line 一行 NMEA 文本
     * @return 如果这一行生成了新点，返回这个点；否则返回 null
     * @throws IOException 写 CSV 失败
     */
    public synchronized  GpsPoint acceptLine(String line) throws IOException
    {
        GpsPoint point=parser.accept(line);
        if(point==null)
            return null;

        /*
            作用：
                检查新生成的点是否与轨迹中最后一个点的 UTC 时间重复；如果重复，就不保存这个新点
            部分分析：
                1. !points.isEmpty()判断非空
                2. points.get(points.size()-1)取到数组里最后一个GPSPoint
                注：ArrayList的访问是get()方法，计算元素数量是size()方法
         */
        if(!points.isEmpty()&&points.get(points.size()-1).getUtc().equals(point.getUtc()))
            return null;

        //没有重复，所以往数组和文件里加点point。
        points.add(point);
        store.append(point);

        //把新生成的点point交给这个监听器，让它执行已注册的回调(即：执行注册时写好的那段代码)。
        for (Consumer<GpsPoint> listener:listeners)
            listener.accept(point);

        return point;
    }


    /** 只清内存里的点(即points数组里的点) */
    private void clearPoints()
    {
        points.clear();
    }

    /** 清空当前轨迹和存储 */
    public synchronized void reset() throws IOException
    {
        //清空当前轨迹
        clearPoints();
        //清空当前解析状态
        parser.reset();
        //清空文件
        store.clear();
    }

    /**
     * 读取一个 NMEA/LOG 文件并重放。
     *
     * <p>会先清空当前轨迹和 CSV，再逐行解析。文件里的错误行直接跳过。
     *
     * @param file NMEA 文本文件
     * @throws IOException 文件读取失败或 CSV 写入失败
     */
    /*
        一、等价于BufferedReader reader = new BufferedReader(new InputStreamReader(
        Files.newInputStream(file), StandardCharsets.ISO_8859_1))
        (在CsvGpsStore.read里也有提到)
            由内向外依次包装了三层：
            1.Files.newInputStream(file):
                返回一个 InputStream，即字节输入流，负责从文件读取原始字节
            2.new InputStreamReader(..., StandardCharsets.ISO_8859_1):
                把字节流按 ISO-8859-1 解码成 Java 字符流
            3.new BufferedReader(...):
                在字符流外面增加缓冲，并提供更方便的按行读取方法
        二、为什么不用：Files.newBufferedReader(file,StandardCharsets.UTF_8)：
            测试时，在处理含有噪声和UBX协议的原生log数据的过程中，
            Files.newBufferedReader抛出MalformedInputException，导致无法正确读取文件内容，
            原因是非ASCII的串口字节在UTF_8字符集中被认为是非法字节序列，所以采用ISO_8859_1字符集
     */
    public void loadNmea(Path file) throws IOException
    {
        reset();
        try(BufferedReader reader=Files.newBufferedReader(file,StandardCharsets.ISO_8859_1))
        {
            String line;
            while((line=reader.readLine())!=null)
            {
                acceptLine(line);
            }
        }
    }

    /**
     * 读取一个已经保存的轨迹 CSV 并重放。
     *
     * <p>先把点全部读进内存，再清空当前存储，避免“读的文件就是正在写的文件”时
     * 把自己清空。
     *
     * @param file 轨迹 CSV
     * @throws IOException 读取或写入失败
     */
    /*
        清空是为了去掉当前会话的旧数据，
        写回是为了让当前存储保存刚打开的新数据；
        先读后清则保证即使打开的是同一个文件也能完成这两步。
     */
    public void loadCsv(Path file)throws IOException
    {
        List<GpsPoint> loaded = CsvGpsStore.read(file);
        reset();                    //清空 points、parser、store
        points.addAll(loaded);      // 把读到的点放回内存
        for (GpsPoint point : loaded) {
            store.append(point);    // 重新写入 CSV
        }
        for (GpsPoint point : loaded) {
            for (Consumer<GpsPoint> listen : listeners) {
                listen.accept(point);
            }
        }
    }

    /**
     * 返回当前点集的只读快照。
     *
     * @return 按时间顺序排列的点
     */
    /*
        根据现有的 points 创建一个新的、只读的快照列表。
        1. 防止外部乱改：直接返回内部 points，别人可以 add/clear，绕过服务的去重、写 CSV 和通知。
        2. 防止线程冲突：串口线程可能正在添加新点，界面正在遍历旧列表；返回副本后两边互不影响，避免 ConcurrentModificationException。
        3. 方法返回后锁就释放了：只在返回前复制一份只读快照，界面之后可以安全地长期使用这个快照。
     */
    public synchronized List<GpsPoint> points()
    {
        return List.copyOf(points);
    }

    /**
     * 把当前点集另存到一个 CSV 文件。
     *
     * @param file 目标文件
     * @throws IOException 写入失败
     */
    public void saveCsv(Path file) throws IOException
    {
        CsvGpsStore.writeAll(file,points());
    }

    /** @return 当前点数量 */
    public synchronized int pointCount()
    {
        return points.size();
    }

    /** @return 最近一个点；没有点时为 null */
    public synchronized GpsPoint lastPoint()
    {
        return points.isEmpty()?null:points.get(points.size()-1);
    }

    /**
     * 两个点之间的水平距离（米）
     *
     * <p>用Haversine公式(计算地球上两个点之间的最短距离):
     * <p>d=2R·asin(√(sin²(Δφ/2)+cosφ₁·cosφ₂·sin²(Δλ/2)));
     * <p>注：R=6371000.0,h=sin²(Δφ/2)+cosφ₁·cosφ₂·sin²(Δλ/2)
     * */
    private static double distance(GpsPoint a,GpsPoint b)
    {
        //十进制度转弧度
        double lat1=Math.toRadians(a.getLat());
        double lat2=Math.toRadians(b.getLat());
        double dLat=lat2-lat1;
        double dLon=Math.toRadians(b.getLon()-a.getLon());
        double h=Math.sin(dLat/2)*Math.sin(dLat/2)
                +Math.cos(lat1)*Math.cos(lat2)*Math.sin(dLon/2)*Math.sin(dLon/2);
        return 2*6371000.0*Math.asin(Math.min(1.0, Math.sqrt(h)));
    }

    /**
     * 累加相邻点的水平距离。
     *
     * @return 轨迹总长，单位米
     */
    public synchronized double distanceMeters()
    {
        double total=0;
        for(int i=1;i<points.size();i++)
        {
            total+=distance(points.get(i-1),points.get(i));
        }
        return total;
    }

    /**
     * 轨迹持续时间。
     *
     * @return 首尾时间差，单位秒；少于 2 个点时为 0
     */
    public synchronized double durationSeconds()
    {
        if(points.size()<2)
            return 0;

        /*
            .toEpochMilli():转成毫秒时间戳
            结果/1000.0：单位换算成秒
         */
        return (points.get(points.size()-1).getUtc().toEpochMilli()
                -points.get(0).getUtc().toEpochMilli())/1000.0;
    }

    /**
     * 关闭轨迹服务：把关闭操作委托给内部的存储对象。
     *
     * <p>通常由 try-with-resources 或 Main.shutdown() 调用；
     * CsvGpsStore.close() 会关闭当前 PrintWriter。
     *
     * @throws IOException 关闭存储时发生 IO 错误
     */
    @Override
    public void close() throws IOException
    {
        /*
            调用处：store.close();

            编译时：store 的类型是 GpsStore
                    → 检查 GpsStore 是否声明了 close()
                    → 有，编译通过

            运行时：store 实际指向 CsvGpsStore
                    → 找到 CsvGpsStore.close()
                    → 执行它的方法体
            体现了多态，例：
                    根据 store 实际指向的对象不同，执行不同的关闭逻辑：
                    store 指向 CsvGpsStore   → CsvGpsStore.close()
                    store 指向 JsonGpsStore  → JsonGpsStore.close()
                    store 指向 DbGpsStore    → DbGpsStore.close()
         */
        store.close();
    }
}
