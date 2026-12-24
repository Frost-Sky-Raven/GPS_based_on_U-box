package ingestion;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortTimeoutException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 串口读取器：打开 COM 口，按行读取 NMEA。
 *
 * <p>依赖 jSerialComm（工程 {@code lib/jSerialComm-2.11.4.jar}）。
 * 这个类只负责“把字节读成一行文本”，NMEA 的语义交给
 * {@link NmeaParser}，这样两个类都好测试。
 */
/*
    这个类只做串口这一层的事：
        listPorts()  看看电脑上有哪些 COM 口
        open()       按 8N1 打开串口，准备读取
        isOpen()     判断串口是否还开着
        readLine()   读一行 NMEA 文本
        close()      关闭输入流和串口

    注意：
        1. 它不解析 $GPGGA、$GPRMC，也不创建 GpsPoint；
        2. 它不创建线程。Main.openSerial() 才是在后台线程里循环调用 readLine()；
        3. 它实现了 AutoCloseable，所以可以写在 try-with-resources 中自动 close()。
 */
public class SerialPortReader implements AutoCloseable {

    /*
        port、reader 是串口连接的内部状态：
            open() 在界面线程里创建并赋值；
            readLine() 在 Main 创建的 serial-reader 后台线程里调用；
            close() 由界面线程在断开串口/退出时调用。
        本类没有对这几个方法加 synchronized，这是当前项目的简化写法；
        正常使用顺序是“先 open()，再启动读取线程；断开时先关闭端口，再让线程退出”，
        不要让多个线程同时调用 open()/close()。
    */

    /** 当前打开的串口；没打开时为 null。 */
    private SerialPort port;

    /** 串口的字符流读取器；open() 创建，close() 后置空。 */
    private BufferedReader reader;

    /**
     * 列出电脑上现有的串口名。
     *
     * @return 例如 ["COM3", "COM4"]
     */
    /*
        SerialPort.getCommPorts() 返回 jSerialComm 枚举到的所有串口。
        这里只取系统端口名保存为 String，界面上的 ComboBox 只需要显示和选择字符串；
        真正打开串口时，再在 open(name, baud) 里用名字调用 SerialPort.getCommPort(name)。
     */
    public static List<String> listPorts() {
        List<String> names = new ArrayList<>();
        SerialPort[] ports = SerialPort.getCommPorts();
        for (SerialPort p : ports) {
            names.add(p.getSystemPortName());
        }
        return names;
    }

    /**
     * 打开串口，参数固定为 8 数据位、1 停止位、无校验（8N1）。
     *
     * @param name 串口名，例如 COM3
     * @param baud 波特率，例如 9600 或 115200
     * @throws IOException 串口不存在、被占用或打开失败
     */
    /*
        执行顺序：
            1. 先 close()：如果之前已经打开过端口，先释放旧 reader 和旧端口；
            2. getCommPort(name)：拿到和 COM 名称对应的 SerialPort 对象；
            3. setComPortParameters(...)：配置波特率、8 个数据位、1 个停止位、无校验，即 8N1；
            4. setComPortTimeouts(...)：读超时 1000 ms，没有数据时 readLine() 不会永远卡住；
            5. openPort()：真正打开端口；返回值是 boolean，不是异常，所以要自己判断；
            6. 把 port.getInputStream() 返回的字节流，依次包装成 InputStreamReader 和
               BufferedReader，并指定 US_ASCII。

        US_ASCII：NMEA 本身是 ASCII 文本；正常的数据字节和 ASCII 字符一一对应，
        用 BufferedReader.readLine() 就能按 $GPGGA 这样的整句读取，行尾换行符由 readLine 处理。
        如果串口打开失败，不创建 reader，后续 isOpen() 会返回 false。
     */
    public void open(String name, int baud) throws IOException {
        close();
        port = SerialPort.getCommPort(name);
        if (port == null) {
            throw new IOException("找不到串口：" + name);
        }
        port.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY);
        // 读超时 1000 ms：没有数据时 readLine 不会永远卡住
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 1000, 0);
        if (!port.openPort()) {
            throw new IOException("打开串口失败：" + name + "（可能被其他程序占用）");
        }
        // 字节流 → ASCII 字符流 → 缓冲按行读取器
        reader = new BufferedReader(new InputStreamReader(
                port.getInputStream(), StandardCharsets.US_ASCII));
    }

    /** @return 串口是否还开着 */
    /*
        先判断 port != null，再调用 port.isOpen()，避免还没 open() 就调用 isOpen() 出现空指针；
        && 会短路：左边为 false 时不会执行右边的 port.isOpen()。
        Main 的串口线程用这个方法来决定 while 是否继续读取。
     */
    public boolean isOpen() {
        return port != null && port.isOpen();
    }

    /**
     * 读一行 NMEA。
     *
     * @return 一行文本；串口关闭或读超时可能返回 null
     * @throws IOException 读取失败
     */
    /*
        调用 BufferedReader.readLine()：
            读到一行，就返回不含行尾换行符的字符串；
            暂时读不到数据时会抛出 jSerialComm 的 SerialPortTimeoutException，
            本方法把它当作“这一次没有数据”返回 null，让后台线程继续等待下一行；
            到达流末尾时也可能返回 null；
            真正的 IO 失败则抛出 IOException。
        如果 reader 还没创建（未 open 或已经 close），直接返回 null，表示没有数据可读。
     */
    public String readLine() throws IOException {
        if (reader == null) {
            return null;
        }
        try {
            return reader.readLine();
        } catch (SerialPortTimeoutException e) {
            // 1000 ms 没收到完整一行并不代表串口断开，继续等待后续数据。
            return null;
        }
    }

    /** 关闭串口；重复调用是安全的。 */
    /*
        关闭顺序与打开顺序相反：
            reader.close() → 关闭 BufferedReader → 关闭 InputStreamReader → 关闭端口输入流
            port.closePort() → 关闭串口
        然后 reader 和 port 都置为 null，表示“当前没有打开的串口”。
        close() 不声明 throws IOException：关闭 reader 时的 IOException 被捕获并忽略，
        因为此时主要目标是继续把串口关掉，而不是让退出流程失败。
        AutoCloseable 的方法原本声明 throws Exception，这里不抛受检异常是允许的。
    */
    @Override
    public void close() {
        try {
            if (reader != null) {
                reader.close();
            }
        } catch (IOException ignored) {
            // 关闭时读失败不关键，继续关串口
        }
        reader = null;
        if (port != null) {
            port.closePort();
            port = null;
        }
    }
}
