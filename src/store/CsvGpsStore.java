package store;

import model.GpsPoint;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * GpsStore 的 CSV 文件实现：把轨迹点逐行写入 UTF-8 文本文件，也能从该文件读回轨迹点。
 *
 * <p>每个 CsvGpsStore 对象对应一个 CSV 文件；构造时和 clear() 时会截断文件并写入表头。
 * 文件写入器由 synchronized 实例方法保护，避免多个线程同时操作同一个 PrintWriter。
 */
public class CsvGpsStore implements GpsStore
{
    /** CSV 表头 */
    private static  final String HEADER=
            "utc,lat,lon,height,msl,fix,sats,hdop,speed,course,source";

    /**
     * 轨迹 CSV 的文件路径。
     *
     * <p>这里用 {@link Path} 而不是 {@code File}，是为了和 NIO 的 {@link Files}
     * 配套使用：{@code Files.newBufferedReader()}、{@code Files.newBufferedWriter()}
     * 可以直接指定 UTF-8 字符集，{@code Files.createDirectories()} 可以方便地
     * 创建父目录。{@code File} 仍然可以用，只是需要先调用 {@code toPath()}；
     * JavaFX 的 {@code FileChooser} 返回的 {@code File} 也是先在界面层转换，
     * 再以 {@code Path} 传给存储层。
     *
     * <p>这个字段只保存文件位置，真正负责读写的是下面的 {@code writer} 和
     * {@code CsvGpsStore} 中的读写方法。
     */
    private final Path file;

    /** 当前打开的写入器；close()之后为 null */
    private PrintWriter writer;

    /** 创建父目录，截断文件(把原来的内容清空)，写入表头 */
    /*
            根据 Path 找到文件
                ↓
            文件不存在就创建；文件存在就清空
                ↓
            按 UTF-8 准备写入字符
                ↓
            套上缓冲
                ↓
            套上 PrintWriter，提供 println
                ↓
            保存为 CsvGpsStore 的 writer 字段，供 append/clear/close 使用
     */
    private void openNewFile() throws IOException
    {
        /*
            求file这个文件所在的文件夹路径：
            先toAbsolutePath()：相对路径转绝对路径，最后再getParent()：取父目录
         */
        Path parent=file.toAbsolutePath().getParent();

        /*
            如果 parent 表示的目录不存在，就创建它；如果已经存在，就什么也不做
            注意：
                1.只会创建目录，而不会创建文件。如果不创建目录就创建文件.则抛出java.nio.file.NoSuchFileException:......
                2.如果parent为 null，调用Files.createDirectories(null)会抛出NullPointerException
         */
        if(parent!=null)
            Files.createDirectories(parent);

        /*
            Files.newBufferedWriter参数解析：
                 file                                       要写的文件
                 StandardCharsets.UTF_8                     文本按 UTF-8 编码写成字节
                 StandardOpenOption.CREATE                  文件不存在就创建
                 StandardOpenOption.TRUNCATE_EXISTING       文件已存在就清空旧内容
                 StandardOpenOption.WRITE                   以写入方式打开

             层次：
                    PrintWriter
                        ↓ 包装
                    BufferedWriter    ← Files.newBufferedWriter() 返回
                        ↓ 包装
                    UTF-8 编码的字符输出
                        ↓
                    file（track.csv）
         */
        writer=new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE));

        //写表头并换行
        writer.println(HEADER);

        //刷新缓冲区
        writer.flush();
    }

    /**
     * 打开（或新建）一个 CSV 文件，并立即写入表头。
     *
     * <p>构造时会清空旧内容，表示开始一次新的记录。
     *
     * @param file CSV 文件路径；父目录不存在会自动创建
     * @throws IOException 文件无法创建或写入
     */
    public CsvGpsStore(Path file)throws IOException
    {
        this.file=file;
        openNewFile();
    }

    /** 关闭当前写入器 */
    private void closeWriter()
    {
        if(writer!=null)
        {
            writer.close();
            writer=null;
        }
    }

    /*
        同步方法：synchronized
        作用：同一个 CsvGpsStore 对象在同一时刻只能有一个线程执行这些同步方法
        线程：main 主线程,JavaFX Application Thread（JavaFX 应用线程）,serial-reader 串口后台线程
     */
    /**
     * 追加一个点，写完后立即 flush。
     *
     * <p>每写一个点就 flush，是为了程序被强行关闭时，已经收到的点不会丢。
     *
     * @param point 要写入的点
     * @throws IOException 写入失败
     */
    @Override
    public synchronized void append(GpsPoint point) throws IOException
    {
        if(writer==null)
            throw new IOException("CSV文件已关闭");
        writer.printf("%s,%.9f,%.9f,%.3f,%.3f,%d,%d,%.3f,%.3f,%.3f,%s\n",
                point.getUtc(),point.getLat(),point.getLon(),
                point.getHeightM(), point.getMslM(), point.getFixType(),
                point.getSatellites(), point.getHdop(), point.getSpeedMps(),
                point.getCourseDeg(), point.getSource());
        writer.flush();
    }

    /**
     * 读取 CSV 文件。
     *
     * @param file 要读取的 CSV 文件
     * @return 按行顺序排列的轨迹点
     * @throws IOException 读取失败或列数不够
     */
    public static List<GpsPoint> read(Path file) throws IOException
    {
        //初始化:ArrayList<E> objectName =new ArrayList<>();
        List<GpsPoint> points=new ArrayList<>();

        /*
            作用：
                按 UTF-8 打开 file 指定的文本文件，得到一个带缓冲的字符读取器 reader；离开 try 块时自动关闭它。
            过程：
                1.打开 file 指向的文件；
                2.按 UTF-8 字符集把文件中的字节解码成字符；
                3.返回一个 BufferedReader。
            等价于：
                new BufferedReader(new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))
         */
        try(BufferedReader reader=Files.newBufferedReader(file,StandardCharsets.UTF_8))
        {
            //读文件第一行，即表头
            String line=reader.readLine();

            /*
                如果文件是空的，没有任何内容可读，readLine() 会返回 null：
                这表示空文件不需要继续解析，直接返回空列表。
             */
            if(line==null)
                return points;
            if(!line.startsWith("utc"))
            {
                throw new IOException("不是轨迹 CSV"+file);
            }

            //行号,用于抛异常时的提示词
            int lineNo=1;

            /*
                reader.readLine()读到文件末尾时返回null
                注意：
                (line=reader.readLine())!=null必须有（），
                否则等价于line = (reader.readLine() != null),报类型不兼容。
             */
            while((line=reader.readLine())!=null)
            {
                lineNo++;
                line=line.trim();
                if(line.isEmpty())
                    continue;

                //传参-1，保留空字符串
                String[] f=line.split(",",-1);
                if(f.length<11)
                    throw new IOException("第 " + lineNo + " 行只有 " + f.length + " 列，应为 11 列");
                try
                {
                    //add():ArrayList方法，将元素插入到可变数组的指定位置（默认是最末尾）
                    points.add(new GpsPoint(
                            Instant.parse(f[0]),
                            Double.parseDouble(f[1]),
                            Double.parseDouble(f[2]),
                            Double.parseDouble(f[3]),
                            Double.parseDouble(f[4]),
                            Integer.parseInt(f[5]),
                            Integer.parseInt(f[6]),
                            Double.parseDouble(f[7]),
                            Double.parseDouble(f[8]),
                            Double.parseDouble(f[9]),
                            f[10]));
                }
                catch (RuntimeException e)
                {
                    /*
                        Instant.parse(f[0])            // 可能抛 DateTimeParseException
                        Double.parseDouble(f[1])       // 可能抛 NumberFormatException
                        Integer.parseInt(f[5])         // 可能抛 NumberFormatException
                        它们都是 RuntimeException 的子类，属于非受检异常。
                        所以try块里可能抛出 RuntimeException异常。

                        为了统一以 IOException 的形式交给上层处理，所以这里做一次“包装转换”
                     */
                    throw new IOException("第 " + lineNo + " 行解析失败：" + line, e);
                }
            }
        }
        return points;
    }

    /**
     * 读取当前文件的全部点。
     *
     * @return 轨迹点列表
     * @throws IOException 读取失败或 CSV 格式不对
     */
    //缓冲区 → flush() → 文件 → read(file) → List<GpsPoint>
    @Override
    public synchronized List<GpsPoint> readAll()throws IOException
    {
        /*
            writer是带缓冲的输出器。前面调用 append() 后，数据可能只写到了缓冲区，还没有完全进入文件。
            所以先writer.flush()把缓冲区里的数据推到文件里，然后再读：
            这样 readAll() 读到的内容是包含最新追加点的。
         */
        if(writer!=null)
            writer.flush();
        return read(file);
    }

    /** 清空当前 CSV 的旧轨迹，重新写入表头后继续记录。 */
    @Override
    public synchronized void clear() throws IOException
    {
        /*
            目的：关闭旧的 writer
            writer.close() 会先把缓冲区里的内容刷新出去，
            再关闭底层的 BufferedWriter 和文件。
            关闭后，旧的 writer 不能继续写入。
         */
        closeWriter();
        /*
            Files.newBufferedWriter的参数StandardOpenOption.TRUNCATE_EXISTING文件已存在就清空旧内容，
            从而起到清空的作用
         */
        openNewFile();
    }

    /** 关闭当前 CSV 写入器；重复调用是安全的。 */
    @Override
    public synchronized void close() throws IOException
    {
        closeWriter();
    }

    /**
     * 把一组点一次性写到一个 CSV 文件（覆盖旧文件）。
     *
     * @param file   目标文件
     * @param points 要写的点
     * @throws IOException 写入失败
     */
    public static void writeAll(Path file,List<GpsPoint> points) throws IOException
    {
         /*
            资源是 CsvGpsStore,而 CsvGpsStore implements GpsStore，所以它也算 AutoCloseable
        */
        try(CsvGpsStore store=new CsvGpsStore(file))
        {
            //for-each（增强型for循环）
            for(GpsPoint point:points)
                store.append(point);
        }
    }
}
