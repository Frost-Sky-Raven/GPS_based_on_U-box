package ui;

import javafx.scene.layout.StackPane;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import model.GpsPoint;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 高德地图视图。
 *
 * <p>加载 {@code map/amap.html}，由高德官方 JS API 2.0 绘制地图、折线和标记。
 * 本类负责把 Java 侧的 {@link GpsPoint} 列表转换成 JavaScript 调用需要的格式。
 *
 * <p>轨迹点通过 JavaScript 函数 {@code setTrack([...])}、{@code setProgress(n)}、
 * {@code appendPoint(lat, lon)} 传进去。页面内部会把 WGS-84 转成 GCJ-02。
 */
/*
    这个类在 JavaFX 界面和高德地图网页之间充当“传话筒”：

        Java 侧（本类）                     网页侧（amap.html）
        ─────────────────                  ─────────────────────────────
        new MapView()                      加载页面，初始化地图
        setPoints(points)                  setTrack([...])：替换整条轨迹
        setProgress(n)                     setProgress(n)：只显示前 n 个点
        appendPoint(point)                 appendPoint(lat, lon)：追加一个实时点
        invalidateMap()                    invalidateMap()：页签切回地图时刷新尺寸

    数据流向是单向的：
        GpsPoint（WGS-84）→ JS 数组 → 网页内 wgs84ToGcj02() 转换 → 高德 Polyline/Marker

    为什么要用 WebView：
        高德 JS API 是 JavaScript 写的，Java 不能直接 new AMap.Map；
        JavaFX 的 WebView 可以显示网页并执行 JS，Java 再通过 WebEngine.executeScript() 调用网页函数。

    如果高德脚本加载失败：
        amap.html 会在自己的页面上显示红色错误提示。
        页面保持 ready=false，本类不会执行 setTrack/setProgress 等 JS 命令。
        用户仍然可以切到“轨迹图”页签查看 Canvas 绘制的轨迹。

    线程要求：
        JavaFX 控件和 WebEngine 只能在 JavaFX Application Thread 上操作。
        本类的方法由 Main 在界面线程调用；串口线程只能通过 Platform.runLater() 间接触发。
 */
public class MapView extends StackPane {

    /** JavaFX 的网页控件。 */
    private final WebView webView = new WebView();

    /** 网页引擎，用来执行 JS。 */
    private final WebEngine engine = webView.getEngine();

    /** 当前整条轨迹（WGS-84）。 */
    /*
        这里保存只读 List.copyOf(newPoints) 的快照；
        但 appendPoint() 是通过“复制一份新列表再加一个点”来更新，不直接修改旧快照。
    */
    private List<GpsPoint> points = List.of();

    /** 当前回放到的点数。 */
    private int progress = 0;

    /** 页面是否已经初始化完成。 */
    /*
        ready = false：网页还没准备好，这时 setTrack/setProgress 的命令先不发，
        但数据仍保存在 points 和 progress 中；等网页发送 MAP_READY 后，
        markReady() 再统一 applyTrack() + applyProgress() 补画。
    */
    private boolean ready = false;

    /** 创建地图视图并加载高德官方 API 页面。 */
    /*
        构造时做两件准备工作：注册 JS alert 回调，然后请求加载 amap.html。

        engine.setOnAlert：网页里的 alert("MAP_READY") 会到这里。
            只有收到 MAP_READY 才调用 markReady()，表示高德地图已经创建成功。

        webView.setContextMenuEnabled(false)：关闭默认右键菜单，避免演示时点到“重新加载”等菜单项。

        注意：new WebView() 和 engine.load() 必须发生在 JavaFX 线程中；
        所以本类在 Main.start() 里创建，不能在串口线程或普通 main 线程直接 new MapView()。
    */
    public MapView() {
        getChildren().add(webView);
        webView.setContextMenuEnabled(false);

        engine.setOnAlert(event -> {
            String data = event.getData();
            if ("MAP_READY".equals(data)) {
                markReady();
            }
        });

        loadPage("amap.html");
    }

    /**
     * 替换整条轨迹。
     *
     * @param newPoints 轨迹点（WGS-84，页面内部负责转 GCJ-02）
     */
    /*
        使用 List.copyOf(newPoints) 保存只读快照，避免外部修改传入列表影响地图数据。
        每次换整条轨迹时，回放进度要归零。
        如果此时网页还没 ready，applyTrack()/applyProgress() 直接返回；
        等网页发送 MAP_READY → markReady() 时会把当前 points 和 progress 补画出来。
    */
    public void setPoints(List<GpsPoint> newPoints) {
        this.points = List.copyOf(newPoints);
        this.progress = 0;
        applyTrack();
        applyProgress();
    }

    /**
     * 实时模式：追加一个点，不重置地图视野。
     *
     * @param point 新收到的点（WGS-84）
     */
    /*
        为什么不用 points.add(point)：
            因为 points 的类型是 List<GpsPoint>，且 List.copyOf() 返回的是不可变列表，不能 add。
            所以这里 new ArrayList<>(points) 复制一份可变的副本，加完新点后再赋回 points。
            这样旧快照不被修改，替换整个引用也符合“不可变快照”的用法。

        地图部分的处理：
            appendPoint() 只在 Java 侧保存点，并调用网页的 appendPoint(lat, lon)。
            网页会把该点按 GCJ-02 画到蓝线/红点上，并调用 map.panTo() 跟随当前位置；
            它不会 setFitView 重新缩放整个轨迹，所以串口实时更新时地图不会每秒跳动。
            如果网页还没 ready，就先只保存点，等 markReady() 补画。
    */
    public void appendPoint(GpsPoint point) {
        if (point == null) {
            return;
        }
        List<GpsPoint> copy = new ArrayList<>(points);
        copy.add(point);
        points = copy;
        progress = points.size();
        if (!ready) {
            return;
        }
        engine.executeScript("appendPoint("
                + String.format(Locale.ROOT, "%.9f", point.getLat()) + ","
                + String.format(Locale.ROOT, "%.9f", point.getLon()) + ")");
    }

    /**
     * 设置回放进度。
     *
     * @param count 已经回放的点数，0..points.size()
     */
    /*
        count 是“显示前几个点”的数量，不是下标：
            0        → 不显示已回放轨迹，只显示整条灰色虚线
            1        → 蓝色进度没有线段，但当前位置红点在第一个点上
            points.size() → 整条轨迹都显示为蓝色
        Math.max(0, Math.min(count, points.size())) 把 count 限制在有效范围，防止越界或负数。
        如果网页还没 ready，applyProgress() 直接返回，progress 的值已经保存在字段中，之后再补画。
    */
    public void setProgress(int count) {
        this.progress = Math.max(0, Math.min(count, points.size()));
        applyProgress();
    }

    /** 切回地图页签时让地图重新计算尺寸，避免地图只显示一半。 */
    /*
        Main 在 TabPane 的选择监听里调用：
            当地图页签重新被选中时，WebView 从隐藏变为可见，容器尺寸可能变了；
            网页里的 invalidateMap() 会调用 map.resize() 校正视野。
        这里先判断函数是否存在（typeof ... === 'function'），避免页面尚未准备好时执行不存在的函数。
    */
    public void invalidateMap() {
        if (!ready) {
            return;
        }
        engine.executeScript("if (typeof invalidateMap === 'function') { invalidateMap(); }");
    }

    /**
     * 加载地图页面。
     *
     * @param fileName 页面文件名（map 目录下）
     */
    /*
        路径是相对路径 Path.of("map", fileName)，所以工程的工作目录必须是项目根目录（Gps）。
        toUri().toString() 把本地路径转成 file:///... 的 URL，WebEngine.load() 接受这种地址。
        加载开始先把 ready 置 false，表示当前页面还不能接收 JS 命令。
        amap.html 初始化完成后会通过 alert('MAP_READY') 通知本类调用 markReady()。
    */
    private void loadPage(String fileName) {
        ready = false;
        Path html = Path.of("map", fileName).toAbsolutePath();
        engine.load(html.toUri().toString());
    }

    /** 页面准备好了就把当前轨迹和进度补画上去。 */
    /*
        网页真正初始化完成前，Main 可能已经调用了 setPoints()/setProgress()，
        那些调用因为 ready=false 没能执行 JS，但数据仍保存在字段里。
        这里把 ready 置 true，再统一 applyTrack() + applyProgress()，
        把之前积压的 setTrack 和进度一次性同步给网页。
        if (ready) return; 防止页面重复发送 MAP_READY 时重复设置。
    */
    private void markReady() {
        if (ready) {
            return;
        }
        ready = true;
        applyTrack();
        applyProgress();
    }

    /** 把轨迹数组转成 JS 数组并调用 setTrack。 */
    /*
        生成给 JS 的二维数组，格式例如：
            [[30.280005000,120.150001667],[30.280001667,120.150013333],...]
        每个内层数组下标 0 是纬度 lat，1 是经度 lon。
        这个顺序是 Java 侧 GpsPoint 的顺序；网页的 setTrack() 会再交换成高德需要的 [经度, 纬度]。
        String.format("%.9f") 控制小数位数；Locale.ROOT 保证小数点是 "."，不会出现逗号小数。
        这里的拼接没有用 JSON 库，是因为数组只含数字和方括号，格式固定且受控。
        注意：applyTrack() 只在 ready 时执行，并且 WebEngine 要在 JavaFX 线程调用。
    */
    private void applyTrack() {
        if (!ready) {
            return;
        }
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < points.size(); i++) {
            GpsPoint p = points.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append('[')
                    .append(String.format(Locale.ROOT, "%.9f", p.getLat()))
                    .append(',')
                    .append(String.format(Locale.ROOT, "%.9f", p.getLon()))
                    .append(']');
        }
        json.append(']');
        engine.executeScript("setTrack(" + json + ")");
    }

    /** 调用 JS 更新回放进度。 */
    /*
        把字段 progress 作为参数传给网页的 setProgress(count)。
        网页收到后会把整条 track 的前 count 个点设置为蓝色进度线，
        并把当前位置红点放到第 count 个点（下标 count-1）。
        如果还没 ready，命令暂时不发；markReady() 时会补发一次当前值。
    */
    private void applyProgress() {
        if (!ready) {
            return;
        }
        engine.executeScript("setProgress(" + progress + ")");
    }
}
