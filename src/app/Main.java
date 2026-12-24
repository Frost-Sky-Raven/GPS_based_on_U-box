package app;

import ingestion.SerialPortReader;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Slider;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.GpsPoint;
import service.GpsTrackService;
import store.CsvGpsStore;
import store.GpsStore;
import ui.MapView;
import ui.TrackPlaybackChart;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * JavaFX 主窗口：读 NMEA / 串口 → 存 CSV → 回放轨迹。
 *
 * <p>界面结构：
 * <pre>
 *   ┌──────────── 工具栏：打开 / 串口 / 导出 / 播放 / 倍速 ────────────┐
 *   │                                                              │
 *   │                  TrackPlaybackChart（轨迹画布）                 │  右侧信息栏
 *   │                                                              │
 *   └──────────────────── 状态栏 ────────────────────────────────────┘
 * </pre>
 *
 * <p>启动方式：
 * <pre>
 *   java --module-path lib --add-modules javafx.controls \
 *        -cp "out;lib/jSerialComm-2.11.4.jar" app.Main
 * </pre>
 */
/*
    Main 是整个程序的入口和“装配点”：

        1. 创建存储 CsvGpsStore 和业务服务 GpsTrackService；
        2. 创建两个显示 View：TrackPlaybackChart（Canvas 轨迹图）和 MapView（地图）；
        3. 把工具栏、页签、右侧信息栏和底部状态栏装进 BorderPane；
        4. 负责文件选择、导出、播放/暂停/倍速、串口连接和退出清理。

    为什么要分成 service、store、ui，而不是把逻辑全写进 Main：
        Main 只负责“界面事件怎么办”，真正的解析在 ingestion、存储在 store、
        业务组合在 service。这样解析和服务可以通过纯 Java 测试验证，不用启动窗口；
        UI 只从 service.points() 拿快照来显示。

    线程对应关系（重要）：
        JavaFX Application Thread（界面线程）：
            start()、按钮事件、AnimationTimer.handle()/onAnimation()、
            Platform.runLater() 提交的任务、loadFile() 里的离线解析都由它执行。
            所以这些代码可以直接修改 Label、MapView、TrackPlaybackChart。

        serial-reader 后台线程（连接串口后才创建）：
            只读串口 → service.acceptLine(line) → 解析和写 CSV。
            它不能直接改 JavaFX 控件，必须通过 service.addListener() 里注册的回调，
            再用 Platform.runLater() 把界面更新排到 JavaFX 线程执行。

    启动参数：
        无参数       → 启动 JavaFX 窗口，默认加载 data/demo.nmea
        --check      → 无界面自检，不启动窗口；run.ps1 -Check 使用
        --file=路径  → 启动后打开指定 NMEA/CSV/LOG 文件
        --autoplay   → 启动后自动开始回放（调试/录屏用）
        --autoclose=秒 → 到时间自动退出（调试/截图用）
 */
public class Main extends Application {

    /*
        路径都是相对路径，相对于 JVM 的工作目录。
        因此运行或调试时，Working directory 必须是工程根目录（例如 D:\Code Homework\java\Gps），
        这样 data\demo.nmea、data\track.csv 才能被找到。
    */

    /** 默认演示数据（没有硬件时使用）。 */
    private static final Path DEFAULT_NMEA = Path.of("data", "demo.nmea");

    /** 默认保存的轨迹 CSV。 */
    private static final Path DEFAULT_CSV = Path.of("data", "track.csv");

    /** 轨迹服务：解析、存储、提供点集。 */
    private GpsTrackService service;

    /** 轨迹画布。 */
    private TrackPlaybackChart chart;

    /** 高德地图视图。 */
    private MapView mapView;

    /** 当前选中的文件/数据源说明。 */
    private Label sourceLabel;

    /** 右侧信息栏的标签。 */
    private Label timeLabel;
    private Label posLabel;
    private Label altLabel;
    private Label fixLabel;
    private Label satLabel;
    private Label hdopLabel;
    private Label speedLabel;
    private Label countLabel;
    private Label distanceLabel;

    /** 底部状态栏。 */
    private Label statusLabel;

    /** 播放按钮。 */
    private Button playButton;

    /** 倍速滑块。 */
    private Slider speedSlider;

    /** 倍速文字。 */
    private Label speedText;

    /*
        回放相关的状态：
            timer       ：JavaFX AnimationTimer，每一帧在 FX 线程回调 handle(now)；
            playing     ：是否正在播放，pause()/play() 会改它；
            currentIndex：当前已经显示到 points 的哪个下标，从 0 开始；
            startIndex  ：这一次从这个下标开始播放；暂停后再继续，不是从 0 重新算；
            startNanos  ：第一次进入 handle(now) 时记下的纳秒时间，0 表示本段播放还没开始计时。

        为什么用“经过的纳秒 × 倍速”而不是每帧固定加 1：
            屏幕刷新不一定刚好 60 次/秒，每帧间隔可能不稳定；
            用 now - startNanos 算真实经过的秒数，再乘倍速，回放速度不会受帧率波动影响。
            例如 5 倍速、经过 2.5 秒，就前进约 12 个 1 Hz 数据点。
    */

    /** 动画计时器。 */
    private AnimationTimer timer;

    /** 是否正在播放。 */
    private boolean playing;

    /** 当前播放到第几个点（从 0 开始）。 */
    private int currentIndex;

    /** 本次播放的起始点下标。 */
    private int startIndex;

    /** 本次播放开始时的纳秒时间；0 表示还没开始计时。 */
    private long startNanos;

    /** 串口读取器；没有连接时为 null。 */
    private SerialPortReader serial;

    /** 串口读取线程。 */
    private Thread serialThread;

    /** 是否处于串口实时模式。 */
    private boolean liveMode;

    /*
        serial 和 serialThread 只在连接串口时使用：
            serial       ：SerialPortReader 对象；get/close 由界面线程调用，readLine 由后台线程调用；
            serialThread ：名为 serial-reader 的 daemon 线程，循环 readLine 并交给 service；
            liveMode     ：true 表示当前是串口实时模式，此时播放按钮禁用，
                            服务监听器会实时更新地图/轨迹图。
        断开串口时 closeSerial() 先把 serial 置 null，再关闭旧端口，
        后台线程下一轮 while(serial != null && serial.isOpen()) 就会退出。
    */

    /**
     * 程序入口。
     *
     * <p>加上 {@code --check} 时只做无界面自检，不启动 JavaFX 窗口。
     */
    public static void main(String[] args) {
        /*
            先检查有没有 --check 或 --check=...：
                这两个参数是 run.ps1 -Check 传进来的，表示不启动 JavaFX 窗口，
                只解析一份 NMEA 并打印点数、距离、首尾点。
                check(args) 返回 0 表示有有效点，1 表示没有有效点或解析失败。
                System.exit(code) 把退出码交给操作系统后直接结束，所以后面不会 launch(args)。

            正常情况执行 launch(args)：
                Application.launch() 是 JavaFX 的启动入口，
                它会创建 JavaFX 运行时、JavaFX Application Thread，然后回调本类的 start(stage)。
                注意：main 线程会把启动工作交给 JavaFX 运行时，
                直接操作界面的 start()/按钮回调/动画都不在普通 main 线程里执行。
        */
        for (String arg : args) {
            if (arg.equals("--check") || arg.startsWith("--check=")) {
                System.exit(check(args));
                return;
            }
        }
        launch(args);
    }

    /**
     * 无界面自检：解析 NMEA，打印点数、距离、首尾点。
     *
     * @return 0 表示成功，1 表示失败
     */
    private static int check(String[] args) {
        /*
            默认检查 data/demo.nmea；
            如果参数中有 --check=路径，就替换成指定的 NMEA 文件（run.ps1 -Check -Nmea 文件）。
            临时存储写到 data/check-track.csv，表示自检不占用正式的 data/track.csv。
        */
        Path file = DEFAULT_NMEA;
        for (String arg : args) {
            if (arg.startsWith("--check=")) {
                file = Path.of(arg.substring("--check=".length()));
            }
        }
        Path csv = Path.of("data", "check-track.csv");

        /*
            try-with-resources：
                GpsTrackService implements AutoCloseable，离开 try 会自动 close()，
                再关闭它内部的 CsvGpsStore 和 PrintWriter。

            s.loadNmea(file)：完整走一遍 NMEA → EpochState → GpsPoint → points → CSV。
            下面依次打印：
                file       输入文件
                points     有效点数量
                note       0 个点时解释通常都是无效定位
                distance_m 总距离（保留 1 位小数）
                first/last 首尾点，用于人工对照时间、经纬度和定位类型
            返回 0/1：调用者可以据此判断自检是否通过；有有效点才算成功。
        */
        try (GpsTrackService s = new GpsTrackService(new CsvGpsStore(csv))) {
            s.loadNmea(file);
            System.out.println("file=" + file);
            System.out.println("points=" + s.pointCount());
            if (s.pointCount() == 0) {
                System.out.println("note=文件能读，但全部为未定位数据（GGA 质量=0 / RMC 状态=V）");
            }
            System.out.println("distance_m=" + String.format(Locale.ROOT, "%.1f", s.distanceMeters()));
            GpsPoint first = s.points().isEmpty() ? null : s.points().get(0);
            GpsPoint last = s.points().isEmpty() ? null : s.points().get(s.points().size() - 1);
            System.out.println("first=" + first);
            System.out.println("last=" + last);
            return s.pointCount() > 0 ? 0 : 1;
        } catch (Exception e) {
            // 读文件、建 CSV、解析过程中的异常统一在这里打印，自检返回 1
            System.out.println("check failed: " + e.getMessage());
            return 1;
        }
    }

    /**
     * JavaFX 应用的启动入口：搭建窗口、注册事件并加载初始数据。
     *
     * @param stage JavaFX 提供的主窗口
     */
    @Override
    public void start(Stage stage) {
        /*
            start() 是 JavaFX 在 JavaFX Application Thread 上回调的“界面启动方法”。
            整个方法按下面的顺序搭建程序：

                ① 建存储和服务
                ② 建轨迹画布、地图和整体布局
                ③ 注册串口新点的监听器
                ④ 建回放动画计时器
                ⑤ 建 Scene、设置标题和关闭事件、显示窗口
                ⑥ 按启动参数决定打开哪个文件、是否自动播放、是否自动退出

            stage 就是主窗口；后面创建的 Scene 会被装进它。
        */

        // ① 启动就准备当前会话的 CSV 存储和服务。
        // 创建 CsvGpsStore 时会截断 data/track.csv 并写入表头；
        // 如果磁盘/权限有问题，IOException 在这里被捕获，提示后退出 JavaFX。
        try {
            GpsStore store = new CsvGpsStore(DEFAULT_CSV);
            service = new GpsTrackService(store);
        } catch (IOException e) {
            showError("无法创建轨迹文件", e);
            Platform.exit();
            return;
        }

        // ② 创建两个显示区域：默认显示高德地图，第二个页签是不依赖地图的 Canvas 轨迹图。
        chart = new TrackPlaybackChart();
        mapView = new MapView();
        BorderPane root = new BorderPane();
        root.setStyle("-fx-font-family: 'Microsoft YaHei', 'Segoe UI'; -fx-font-size: 13px;");

        // 地图是最终展示的主要视图；离线或地图瓦片加载失败时可以切到“轨迹图”
        Tab mapTab = new Tab("地图", mapView);
        mapTab.setClosable(false);
        Tab chartTab = new Tab("轨迹图", chart);
        chartTab.setClosable(false);
        TabPane centerTabs = new TabPane(mapTab, chartTab);
        centerTabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        centerTabs.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            if (newTab == mapTab) {
                // 地图页签隐藏期间容器尺寸可能变化，重新选回来时通知网页重新计算视野大小
                mapView.invalidateMap();
            }
        });

        // BorderPane 的区域：上=工具栏，中=页签，右=信息栏，下=状态栏
        root.setTop(buildToolbar(stage));
        root.setCenter(centerTabs);
        root.setRight(buildInfoPanel());

        statusLabel = new Label("准备就绪");
        statusLabel.setPadding(new Insets(6, 12, 6, 12));
        statusLabel.setStyle("-fx-background-color: #f3f3f3; -fx-border-color: #dddddd;");
        root.setBottom(statusLabel);

        /*
            ③ 监听器注册：service 每生成一个有效点就会调用 listener.accept(point)。

            回调的线程取决于谁调用了 service.acceptLine()：
                离线 loadNmea()：JavaFX 线程；
                串口 serial-reader 线程：后台线程。

            JavaFX 的 Label、地图的 WebEngine、Canvas 都只能在 JavaFX 线程访问，
            所以这里用 Platform.runLater(...) 把整段界面更新排进 FX 事件队列。
            runLater 本身不是新线程，它只是把 Runnable 交给已有的 JavaFX 线程去执行。

            liveMode 判断：
                离线加载文件时 liveMode=false，回调直接 return；
                文件读完后由 loadFile() 一次性设置地图、轨迹图和信息。
                只有串口实时模式 liveMode=true 时，才每收到一个点就追加显示。

            更新方式：
                chart.setPoints(all); chart.showAll(); → 轨迹图直接显示全部点到最新
                mapView.appendPoint(point);             → 地图只追加新点，不重新 fit 整个视野
                currentIndex、updateInfo、updateCount → 当前点和点数/距离/时长同步刷新
        */
        service.addListener(point -> Platform.runLater(() -> {
            if (!liveMode) {
                return;
            }
            List<GpsPoint> all = service.points();
            chart.setPoints(all);
            chart.showAll();
            mapView.appendPoint(point);
            currentIndex = all.size() - 1;
            updateInfo(point);
            updateCount();
            statusLabel.setText("串口实时接收：已收到 " + all.size() + " 点");
        }));

        /*
            ④ AnimationTimer：JavaFX 的动画计时器。
            调用 timer.start() 后，FX 线程每一帧调用 handle(now)，这里转给 onAnimation(now)。
            它不创建新线程，也不会阻塞界面；真正的下标计算和控件更新在 onAnimation() 中。
        */
        timer = new AnimationTimer() {
            /** AnimationTimer 每帧回调；把当前纳秒时间交给 onAnimation() 计算回放进度。 */
            @Override
            public void handle(long now) {
                onAnimation(now);
            }
        };

        /*
            ⑤ 创建 Scene 并显示窗口。
            960×640 是初始大小：1366×768 的笔记本上也能完整显示右侧 285 宽的信息栏；
            用户可以继续拖动放大窗口。
            setOnCloseRequest：点窗口右上角关闭按钮时先调用 shutdown() 停止动画和关闭资源。
            stage.setX/Y(20,20)：固定放到屏幕左上附近，避免不同缩放比例下窗口跑出屏幕。
        */
        Scene scene = new Scene(root, 960, 640);
        stage.setTitle("GPS 轨迹回放 · JavaFX");
        stage.setScene(scene);
        stage.setOnCloseRequest(event -> shutdown());
        stage.show();
        // 固定放到左上角，避免不同缩放比例下 centerOnScreen 把右侧信息栏挤出屏幕
        stage.setX(20);
        stage.setY(20);

        /*
            ⑥ 初始文件与调试参数。
            getParameters().getNamed() 读取 --key=value 形式的 JavaFX 命名参数：
                --file=data\test-route.nmea → 启动后打开这个文件；
                若没有 --file，则用 DEFAULT_NMEA（data/demo.nmea）。
            文件存在就调用 loadFile()；不存在不弹异常，只在状态栏提示并清空右侧信息。
        */
        String fileArg = getParameters().getNamed().get("file");
        Path startFile = fileArg != null ? Path.of(fileArg) : DEFAULT_NMEA;
        if (Files.exists(startFile)) {
            loadFile(startFile);
        } else {
            statusLabel.setText("没有找到 " + startFile + "，请点击“打开 NMEA/CSV”选择文件");
            clearInfo();
        }
        // 调试用：--autoplay 是原始参数（不带值），启动后立即调用 play() 自动播放
        if (getParameters().getRaw().contains("--autoplay")) {
            play();
        }

        /*
            调试用：--autoclose=秒 到时间自动退出，方便自动截图或无人值守测试。
            PauseTransition 也是在 FX 线程计时；时间到了调用 shutdown() 正常释放资源后退出。
        */
        String autoClose = getParameters().getNamed().get("autoclose");
        if (autoClose != null) {
            PauseTransition pause = new PauseTransition(Duration.seconds(Double.parseDouble(autoClose)));
            pause.setOnFinished(event -> shutdown());
            pause.play();
        }
    }

    /** 创建顶部工具栏。 */
    private ToolBar buildToolbar(Stage stage) {
        /*
            工具栏上的控件按从左到右的顺序放进 ToolBar：
                打开 NMEA/CSV → chooseFile(stage)：选文件并 loadFile()
                连接串口     → chooseSerial(stage)：弹 COM/波特率对话框，再 openSerial()
                导出 CSV     → chooseExport(stage)：把当前轨迹另存到用户选择的文件
                播放/暂停    → 同一个 playButton，根据 playing 切换
                回到起点     → resetPlayback()
                倍速         → 1～20 的 Slider，默认 5，旁边 speedText 显示“5x”

            setOnAction(event -> ...) 是 JavaFX 的事件回调：按钮被点击时在 FX 线程执行。
            这里保存 playButton、speedSlider、speedText 为字段：
                play()/pause()/stopPlayback() 要修改按钮文字、禁用状态；
                onAnimation() 要读取 speedSlider.getValue()；
                openSerial()/closeSerial() 要禁用/恢复播放按钮。
        */
        Button openButton = new Button("打开 NMEA/CSV");
        openButton.setOnAction(event -> chooseFile(stage));

        Button serialButton = new Button("连接串口");
        serialButton.setOnAction(event -> chooseSerial(stage));

        Button exportButton = new Button("导出 CSV");
        exportButton.setOnAction(event -> chooseExport(stage));

        playButton = new Button("播放");
        playButton.setOnAction(event -> {
            if (playing) {
                pause();
            } else {
                play();
            }
        });

        Button resetButton = new Button("回到起点");
        resetButton.setOnAction(event -> resetPlayback());

        speedSlider = new Slider(1, 20, 5);
        speedSlider.setPrefWidth(120);
        speedText = new Label("5x");
        /*
            valueProperty().addListener(...)：Slider 的值变化时自动更新倍速文字。
            String.format(Locale.ROOT, "%.0fx", newValue.doubleValue()) 把 5.0 显示为 "5x"。
            注意：这里只改显示文字；真正用倍速计算下标在 onAnimation() 中读 speedSlider.getValue()。
        */
        speedSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            speedText.setText(String.format(Locale.ROOT, "%.0fx", newValue.doubleValue()));
        });

        HBox speedBox = new HBox(6, new Label("倍速"), speedSlider, speedText);
        speedBox.setAlignment(Pos.CENTER_LEFT);

        return new ToolBar(openButton, serialButton, exportButton,
                new Separator(), playButton, resetButton, speedBox);
    }

    /** 创建右侧信息栏。 */
    private VBox buildInfoPanel() {
        /*
            右侧栏显示三组信息，全部是 JavaFX Label：
                数据源：当前文件名，或“串口 COMx @ 波特率”
                当前点：UTC/北京时间、WGS-84 经纬度、椭球高、海拔、定位类型、卫星数、HDOP、速度、航向
                轨迹：当前已显示点数/总点数、总距离、时长

            这里只是创建标签并保存到字段；具体文字由 updateInfo()/updateCount() 更新，
            没有点时 clearInfo() 会全部改成“—”。
        */
        sourceLabel = new Label("—");
        sourceLabel.setWrapText(true);
        sourceLabel.setStyle("-fx-text-fill: #555555;");

        timeLabel = new Label("—");
        posLabel = new Label("—");
        altLabel = new Label("—");
        fixLabel = new Label("—");
        satLabel = new Label("—");
        hdopLabel = new Label("—");
        speedLabel = new Label("—");
        countLabel = new Label("—");
        distanceLabel = new Label("—");

        /*
            坐标系提示：
                GpsPoint 的 lat/lon 保存的是 GPS 原始的 WGS-84；
                高德地图页面在绘制前会把 WGS-84 转成 GCJ-02；
                所以右侧显示的是 WGS-84，地图上看到的是 GCJ-02，二者数值不是同一个基准。
        */
        Label coordNote = new Label("右侧经纬度为 WGS-84；地图显示已转为 GCJ-02（高德）");
        coordNote.setWrapText(true);
        coordNote.setStyle("-fx-text-fill: #888888; -fx-font-size: 11px;");

        // VBox 的构造参数依次是子节点；间距 8 像素，new Separator() 用来分隔三个信息组
        VBox box = new VBox(8,
                sectionTitle("数据源"), sourceLabel,
                new Separator(),
                sectionTitle("当前点"),
                timeLabel, posLabel, coordNote, altLabel,
                fixLabel, satLabel, hdopLabel, speedLabel,
                new Separator(),
                sectionTitle("轨迹"),
                countLabel, distanceLabel);
        box.setPadding(new Insets(12));
        box.setPrefWidth(285);
        box.setStyle("-fx-background-color: white; -fx-border-color: #dddddd;");
        return box;
    }

    /** 小标题。 */
    /*
        右侧栏的“数据源/当前点/轨迹”等小标题共用这个工厂方法：
            创建一个 Label，设置加粗、深灰色字体，然后返回。
        方法是 static 的：它不需要访问 Main 的实例字段，只负责生成一个样式相同的标签。
    */
    private static Label sectionTitle(String text) {
        Label label = new Label(text);
        label.setStyle("-fx-font-weight: bold; -fx-text-fill: #333333;");
        return label;
    }

    /** 选择并加载 NMEA/CSV 文件。 */
    private void chooseFile(Stage stage) {
        /*
            点击“打开 NMEA/CSV”时调用。

            1. closeSerial()：如果正在串口实时接收，先断开，避免串口线程和文件加载
               同时往 service 里喂数据，破坏 NMEA 历元配对；
            2. FileChooser：默认打开工程根目录下的 data 文件夹；
               过滤器只显示 *.nmea、*.txt、*.csv，也留了“所有文件”选项；
            3. showOpenDialog() 是阻塞式模态对话框：用户选择并确认后返回 File，取消返回 null；
            4. file.toPath() 转成 Path（服务层统一使用 Path），交给 loadFile()。
        */
        closeSerial();
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择 NMEA 或轨迹 CSV");
        Path dataDir = Path.of("data").toAbsolutePath();
        if (Files.isDirectory(dataDir)) {
            chooser.setInitialDirectory(dataDir.toFile());
        }
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("NMEA / CSV", "*.nmea", "*.txt", "*.csv"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));
        File file = chooser.showOpenDialog(stage);
        if (file != null) {
            loadFile(file.toPath());
        }
    }

    /** 加载文件并重置回放。 */
    private void loadFile(Path file) {
        /*
            无论打开哪种文件，先 stopPlayback()，让旧的回放动画停止并恢复播放按钮文字。

            根据扩展名分流：
                .csv → service.loadCsv(file)：先读成 List<GpsPoint>，再重写当前存储和内存；
                其它（.nmea/.txt 等）→ service.loadNmea(file)：逐行解析原始 NMEA。
            两者都会走 reset()，所以旧的 points、解析状态和 data/track.csv 会被新数据替换。

            加载完拿到的 points = service.points() 是只读快照：
                chart.setPoints(points)、chart.setVisibleCount(0) → 轨迹图显示整条灰色路线，回放归零；
                mapView.setPoints(points)、mapView.setProgress(0) → 地图显示整条轨迹和起点/终点；
                currentIndex = 0 → 下一次 play() 从头开始；
                sourceLabel 显示文件名。

            若 points 为空：
                clearInfo() 把右侧当前点/统计清成“—”，状态栏说明“没有有效定位点”；
                gps.nmea 就属于这种情况，它是全部无效定位的日志。
            否则：
                updateInfo(points.get(0)) 显示第一个点，updateCount() 显示点数和全程距离；
                状态栏报告已加载多少点、点击播放。

            文件读取、CSV/日志格式错误等由 IOException 捕获，用 showError("加载文件失败", e) 弹窗。
        */
        stopPlayback();
        try {
            if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
                // 扩展名统一转小写再判断，.CSV 也能识别
                service.loadCsv(file);
            } else {
                service.loadNmea(file);
            }
            List<GpsPoint> points = service.points();
            chart.setPoints(points);
            chart.setVisibleCount(0);
            mapView.setPoints(points);
            mapView.setProgress(0);
            currentIndex = 0;
            sourceLabel.setText(file.getFileName().toString());
            if (points.isEmpty()) {
                // 文件能读但没有有效定位：不要保留上一个文件的首点信息或旧轨迹统计
                clearInfo();
                statusLabel.setText("文件已读取，但没有有效定位点（GGA 质量=0 或 RMC 状态=V；"
                        + "通常是天线没收到卫星），请到室外等待定位后重新录制：" + file);
            } else {
                // 只加载还没播放：显示首点信息和播放按钮提示，进度仍为 0
                updateInfo(points.get(0));
                updateCount();
                statusLabel.setText("已加载 " + file.getFileName() + "：" + points.size()
                        + " 个点，点击“播放”开始回放（全程 "
                        + String.format(Locale.ROOT, "%.1f", service.distanceMeters()) + " 米）");
            }
            playButton.setDisable(false);
        } catch (IOException e) {
            showError("加载文件失败", e);
        }
    }

    /** 选择导出位置并保存 CSV。 */
    /*
        导出和“默认自动保存到 data/track.csv”不是一回事：
            默认的 store.append() 是每收到一个有效点就写当前存储；
            chooseExport() 是用户主动把当前内存中的全部点另存到指定文件。
        具体写入由 GpsTrackService.saveCsv(file) → CsvGpsStore.writeAll() 完成。

        处理流程：
            1. 先看 service.pointCount()：
               没有有效点就不弹保存框，直接在状态栏提示“还没有轨迹点可以导出”；
            2. 创建 FileChooser，默认文件名 track-export.csv，初始目录是 data；
            3. showSaveDialog() 返回 File；如果用户取消，返回 null，直接 return；
            4. service.saveCsv(file.toPath()) 可能抛 IOException（磁盘、权限等），
               捕获后用 showError() 弹错误对话框；成功则状态栏显示绝对路径。

        注意：导出不会改变内存中的 points，也不会切换当前 store 的写入文件，
        只是把当前轨迹复制保存到用户选择的另一个 CSV。
    */
    private void chooseExport(Stage stage) {
        if (service.pointCount() == 0) {
            statusLabel.setText("还没有轨迹点可以导出");
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("导出轨迹 CSV");
        chooser.setInitialFileName("track-export.csv");
        Path dataDir = Path.of("data").toAbsolutePath();
        if (Files.isDirectory(dataDir)) {
            chooser.setInitialDirectory(dataDir.toFile());
        }
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) {
            return;
        }
        try {
            service.saveCsv(file.toPath());
            statusLabel.setText("已导出：" + file.getAbsolutePath());
        } catch (IOException e) {
            showError("导出失败", e);
        }
    }

    /** 点击“播放”或“暂停”。 */
    private void play() {
        /*
            两种情况不能播放：
                liveMode 为 true：当前是串口实时数据，不是录制好的轨迹，播放按钮已禁用；
                service.pointCount() == 0：没有可播放的点（例如 gps.nmea 加载后为 0 个点）。

            如果已经播放到最后一个点，再点“播放”要重播：
                currentIndex 回到 0，轨迹图和地图进度都清零，再从头开始。

            正常开始/继续：
                startIndex = currentIndex：记住本次从哪个下标开始；
                startNanos = 0：还没记起始时间，等 onAnimation 第一帧再记现在；
                playing = true，按钮变“暂停”，状态栏显示正在回放，然后 timer.start()。
                AnimationTimer.start() 只是向 JavaFX 注册每帧回调，不会阻塞当前 FX 线程。
        */
        if (liveMode || service.pointCount() == 0) {
            return;
        }
        if (currentIndex >= service.pointCount() - 1) {
            currentIndex = 0;
            chart.setVisibleCount(0);
            mapView.setProgress(0);
        }
        startIndex = currentIndex;
        startNanos = 0;
        playing = true;
        playButton.setText("暂停");
        statusLabel.setText("正在回放…");
        timer.start();
    }

    /** 暂停播放，记住当前点。 */
    private void pause() {
        /*
            timer.stop() 让 JavaFX 不再每帧调用 onAnimation()；
            playing 置 false，按钮恢复“播放”。
            chart.getVisibleCount() 是已经显示的点数（例如 93），
            当前显示的最后一个点下标是 visibleCount - 1（92），
            所以 currentIndex 保存这个下标，下次 play() 会从这里继续。
            Math.max(0, ...) 防止还没开始回放（visibleCount=0）时算出 -1。
        */
        timer.stop();
        playing = false;
        playButton.setText("播放");
        currentIndex = Math.max(0, chart.getVisibleCount() - 1);
        statusLabel.setText("已暂停");
    }

    /** 停止播放（切换文件时用）。 */
    private void stopPlayback() {
        /*
            与 pause() 的区别：
                pause() 是用户主动暂停，要记住 currentIndex，状态显示“已暂停”；
                stopPlayback() 是切换文件/打开串口/关闭前的内部清理，只停计时器、恢复按钮文字，
                不在这里改 currentIndex 或状态栏，具体由调用者决定下一步怎么处理。
            if (timer != null)、if (playButton != null)：
                start() 中途失败或尚未创建控件时也可能调用，避免空指针。
        */
        if (timer != null) {
            timer.stop();
        }
        playing = false;
        if (playButton != null) {
            playButton.setText("播放");
        }
    }

    /** 回到起点。 */
    private void resetPlayback() {
        /*
            “回到起点”不仅要停回放、进度归零，还要把右侧“当前点”信息恢复为首点信息：
                stopPlayback() 停 timer；
                currentIndex = 0；
                chart.setVisibleCount(0)：不画蓝色回放线，但灰色完整路线还在；
                mapView.setProgress(0)：地图隐藏当前位置红点，只保留整条灰色轨迹；
                service.points() 取只读快照，若非空则 updateInfo(首点)；
                updateCount() 刷新技术统计（当前显示点数变为 0，总距离/时长仍显示）；
                statusLabel 提示“已回到起点”。
        */
        stopPlayback();
        currentIndex = 0;
        chart.setVisibleCount(0);
        mapView.setProgress(0);
        List<GpsPoint> points = service.points();
        if (!points.isEmpty()) {
            updateInfo(points.get(0));
        }
        updateCount();
        statusLabel.setText("已回到起点");
    }

    /** 每帧动画：按倍速推进点下标。 */
    private void onAnimation(long now) {
        /*
            这是回放的核心计算，由 AnimationTimer 在每一帧自动调用。
            now 是 JavaFX 传来的纳秒时间戳；它不要求从 0 开始，只用于求时间差。

            计算步骤：
                1. 如果没在播放（playing=false），直接返回；
                2. 本次播放第一帧时把 now 记到 startNanos（0 当哨兵，表示还没开始计时）；
                3. total = 当前点数，若为 0 就 pause()；
                4. elapsedSeconds = (now - startNanos) / 1_000_000_000.0：
                    把纳秒差换成秒，必须是浮点除法；
                5. index = startIndex + (int)(elapsedSeconds * speedSlider.getValue())：
                    采样数据按 1 Hz 设计，5 倍速表示每秒显示 5 个点；
                    因为是“经过时间 × 倍速”，不是“每帧 +1”，实际帧率略低也不会拖慢回放；
                6. Math.min(index, total - 1)：不能超过最后一个点的下标；
                7. 只有 index 与 currentIndex 不同才更新控件，避免同一帧重复刷新：
                        chart.setVisibleCount(index + 1)：
                            visibleCount 是“显示前几个点”，下标 index 对应数量 index+1；
                        mapView.setProgress(index + 1)：同上；
                        updateInfo(service.points().get(index))：右侧显示当前点；
                        updateCount()：更新“点数 x / 总数”；
                8. 如果已经到最后一个点，pause() 停表，并把状态栏改为“回放结束”。
        */
        if (!playing) {
            return;
        }
        if (startNanos == 0) {
            startNanos = now;
        }
        int total = service.pointCount();
        if (total == 0) {
            pause();
            return;
        }
        double elapsedSeconds = (now - startNanos) / 1_000_000_000.0;
        int index = startIndex + (int) (elapsedSeconds * speedSlider.getValue());
        index = Math.min(index, total - 1);
        if (index != currentIndex) {
            currentIndex = index;
            // 下标 index 的“点”对应显示前 index + 1 个点（包含当前点）
            chart.setVisibleCount(index + 1);
            mapView.setProgress(index + 1);
            updateInfo(service.points().get(index));
            updateCount();
        }
        if (index >= total - 1) {
            // 最后一帧仍先把最后一个点显示出来，然后才暂停并把文字改成“回放结束”
            pause();
            statusLabel.setText("回放结束");
        }
    }

    /** 弹出串口选择对话框；连接成功后后台读串口。 */
    private void chooseSerial(Stage stage) {
        /*
            点击“连接串口”的处理。它有两种语义：
                如果 liveMode==true（已经连接）：这个按钮相当于“断开串口”，
                    调用 closeSerial() 后直接返回，不弹对话框；
                如果没有连接：弹出对话框，让用户选择 COM 口并输入波特率。

            对话框内容：
                ComboBox<String> portBox：下拉列出 SerialPortReader.listPorts() 找到的端口；
                    setEditable(true) 允许用户手动输入列表里没有的 COM 名；
                    列表为空时先给默认值“COM3”方便手动改。
                TextField baudField：默认 9600，也可输入 115200 等。

            Dialog<ButtonType> + showAndWait()：
                会阻塞 FX 线程等待用户操作，但这是模态对话框的正常用法；
                结果不是“连接”按钮（点了取消或关闭）就直接 return。

            portBox.getValue() 可能为 null；后续 openSerial() 会检查 blank。
            Integer.parseInt(baudField.getText().trim()) 解析波特率：
                输入不是整数会抛 NumberFormatException，这里捕获后只在状态栏提示，不打开串口。
            校验通过后调用 openSerial(portName, baud) 去真正打开。
        */
        if (liveMode) {
            closeSerial();
            return;
        }
        List<String> ports = SerialPortReader.listPorts();
        ComboBox<String> portBox = new ComboBox<>();
        portBox.getItems().addAll(ports);
        portBox.setEditable(true);
        portBox.setValue(ports.isEmpty() ? "COM3" : ports.get(0));
        TextField baudField = new TextField("9600");

        VBox content = new VBox(8,
                new Label("串口（COM 号）"), portBox,
                new Label("波特率（常用 9600 或 115200）"), baudField);
        content.setPadding(new Insets(12));

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("连接串口");
        dialog.initOwner(stage);
        dialog.getDialogPane().setContent(content);
        ButtonType connectType = new ButtonType("连接", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(connectType, ButtonType.CANCEL);
        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isEmpty() || result.get() != connectType) {
            return;
        }
        String portName = portBox.getValue();
        int baud;
        try {
            baud = Integer.parseInt(baudField.getText().trim());
        } catch (NumberFormatException e) {
            statusLabel.setText("波特率不是整数：" + baudField.getText());
            return;
        }
        openSerial(portName, baud);
    }

    /** 打开串口并启动读取线程。 */
    private void openSerial(String portName, int baud) {
        /*
            串口模式启动流程：
                1. portName 为 null 或空白字符串：提示用户填 COM 名，直接返回；
                2. stopPlayback()：停掉离线回放的动画，串口模式下不再使用回放计时器；
                3. 先 new SerialPortReader().open(portName, baud)：
                    如果 COM 不存在、被占用或打开失败，会抛 IOException，
                    此时还没有清空当前轨迹；失败后提示并 closeSerial()，原来的演示数据仍可保留；
                4. 打开成功后才把新对象赋给 serial，并 service.reset()：
                    清空旧 points / 解析器状态 / data/track.csv，开始一次新的实时记录；
                5. 轨迹图、地图清空为 List.of()，sourceLabel 显示“串口 COMx @ 波特率”，
                    liveMode=true，playButton.setDisable(true)（实时流不能回放），
                    状态栏提示等待 GPS 数据；
                6. 创建 serial-reader 线程读取串口。
        */
        if (portName == null || portName.isBlank()) {
            statusLabel.setText("请填写串口名，例如 COM3");
            return;
        }
        stopPlayback();
        try {
            // 先确认串口能打开，再清空当前轨迹；避免开错 COM 口时把已加载的演示数据清掉
            SerialPortReader newSerial = new SerialPortReader();
            newSerial.open(portName, baud);
            serial = newSerial;
            service.reset();
            chart.setPoints(List.of());
            mapView.setPoints(List.of());
            mapView.setProgress(0);
            sourceLabel.setText("串口 " + portName + " @ " + baud);
            liveMode = true;
            playButton.setDisable(true);
            statusLabel.setText("串口已打开，等待 GPS 数据…");

            /*
                后台线程只做“读一行，交给 service”这一件事：
                    serial.readLine()：阻塞等待串口数据；读超时/暂无数据时返回 null，
                        此时 sleep(20) 再继续，避免空转占满 CPU；
                    service.acceptLine(line)：内部是 synchronized，会解析、生成有效点、
                        写 CSV，并在有新点时调用监听器；
                    监听器已经用 Platform.runLater() 把界面更新转回 FX 线程，
                        所以这里绝不能直接调用 chart/mapView/Label。

                线程名 serial-reader 方便调试器/线程列表识别；
                setDaemon(true)：主窗口退出时，即使该线程还在 readLine，也不会阻止 JVM 结束。

                正常断开时 closeSerial() 先把 serial 置 null 再关闭旧端口：
                    readLine 返回 null 或抛异常 → 下一轮 while 条件为 false → 线程退出；
                    catch 中用 if (!isClosed()) 判断：正常关闭时 serial==null，不弹错误；
                    只有非主动关闭时发生的异常才用 runLater 更新状态栏。
            */
            serialThread = new Thread(() -> {
                try {
                    while (serial != null && serial.isOpen()) {
                        String line = serial.readLine();
                        if (line == null) {
                            Thread.sleep(20);
                            continue;
                        }
                        service.acceptLine(line);
                    }
                } catch (Exception e) {
                    if (!isClosed()) {
                        Platform.runLater(() -> statusLabel.setText("串口读取错误：" + e.getMessage()));
                    }
                }
            }, "serial-reader");
            serialThread.setDaemon(true);
            serialThread.start();
        } catch (IOException e) {
            showError("打开串口失败", e);
            closeSerial();
        }
    }

    /** 是否已经在关闭串口过程中（避免退出时再弹错误）。 */
    private boolean isClosed() {
        /*
            closeSerial() 的第一步就是把 serial 字段置为 null。
            后台线程的 catch 中调用 isClosed()：
                true  → 这次异常/退出是因为我们主动断开串口或关闭窗口，不必报错；
                false → 串口本来还开着却读到异常，需要在状态栏提示“串口读取错误”。
        */
        return serial == null;
    }

    /** 断开串口，恢复按钮状态。 */
    private void closeSerial() {
        /*
            关闭顺序：
                1. 先把当前 serial 保存到局部变量 old；
                2. 把字段 serial 置为 null，让后台线程下一轮 while 条件不成立；
                3. old.close()：关闭 BufferedReader 和端口，唤醒阻塞的读取；
                4. 如果之前是 liveMode：
                    把 liveMode 置 false，恢复播放按钮可用，状态栏提示“串口已断开”。

            为什么先 serial = null 再 old.close()：
                后台线程 catch 里用 isClosed() 判断 serial==null，可区分“我方主动关闭”和真正读取错误；
                serial.reader 的 close 可能让 readLine 抛 IOException，此时正是预期行为。
            这里不 join 等待后台线程退出；daemon 线程会很快退出，不影响界面。
            如果本来就没连接（old==null、liveMode==false），调用什么也不做，可重复调用。
        */
        SerialPortReader old = serial;
        serial = null;
        if (old != null) {
            old.close();
        }
        if (liveMode) {
            liveMode = false;
            playButton.setDisable(false);
            statusLabel.setText("串口已断开");
        }
    }

    /** 更新右侧“当前点”信息。 */
    private void updateInfo(GpsPoint point) {
        /*
            把当前点的数据写到右侧 Label。
            参数 point 为 null 时清空显示，其余情况按固定格式设置文本：

                timeLabel  ：point.utcText() 是 UTC，point.beijingText() 是同一时刻的北京时间；
                posLabel   ：纬度、经度都保留 7 位小数，并明确单位是度；这是 WGS-84 原始坐标；
                altLabel   ：椭球高 getHeightM() 和海拔 getMslM()，fmt() 处理 NaN 并保留 1 位小数；
                fixLabel   ：fixName() 把 2 返回 "2D"、3 返回 "3D"、其他返回“无定位”；
                satLabel   ：卫星数；
                hdopLabel  ：水平精度因子；
                speedLabel ：速度 m/s 和航向角度。

            \n 是 Label 文本中的换行，让一个 Label 显示两行（例如 UTC 和北京时间）。
            所有格式化都使用 Locale.ROOT，保证小数点是 "."。
            这里只更新界面 Label，不修改 GpsPoint 或 service 的数据。
        */
        if (point == null) {
            clearInfo();
            return;
        }
        timeLabel.setText("UTC  " + point.utcText() + "\n北京 " + point.beijingText());
        posLabel.setText(String.format(Locale.ROOT,
                "纬度  %.7f°\n经度  %.7f°", point.getLat(), point.getLon()));
        altLabel.setText("椭球高  " + fmt(point.getHeightM()) + " m\n海拔    "
                + fmt(point.getMslM()) + " m");
        fixLabel.setText("定位    " + point.fixName());
        satLabel.setText("卫星    " + point.getSatellites() + " 颗");
        hdopLabel.setText("HDOP   " + fmt(point.getHdop()));
        speedLabel.setText("速度    " + fmt(point.getSpeedMps()) + " m/s   航向 "
                + fmt(point.getCourseDeg()) + "°");
    }

    /** 清空右侧信息。 */
    private void clearInfo() {
        /*
            把右侧所有动态 Label 恢复为“—”。
            用于：
                刚启动还没 loadFile()；
                loadFile() 读到一个没有有效点的文件（例如 data/gps.nmea）；
                updateInfo(null)。
            注意：它只清显示，不清 service 的 points，也不清地图/轨迹图；
            这些数据由 loadFile() 或 reset() 单独处理。
        */
        timeLabel.setText("—");
        posLabel.setText("—");
        altLabel.setText("—");
        fixLabel.setText("—");
        satLabel.setText("—");
        hdopLabel.setText("—");
        speedLabel.setText("—");
        countLabel.setText("—");
        distanceLabel.setText("—");
    }

    /** 更新轨迹统计。 */
    private void updateCount() {
        /*
            total = service.pointCount()：当前轨迹总点数；
            chart.getVisibleCount()：已经回放显示的点数（0..total），
                Math.min(..., total) 再做一次保护，保证显示不会出现“x / total”中 x 大于 total。
            distanceMeters() 和 durationSeconds() 都是服务层计算好的总距离/总时长：
                %.1f m → 保留 1 位小数米；%.0f s → 时长取整秒显示。
            这个 Label 在每次 onAnimation 推进、add/load 文件、收到串口新点后都会刷新。
        */
        int total = service.pointCount();
        countLabel.setText("点数 " + Math.min(chart.getVisibleCount(), total) + " / " + total);
        distanceLabel.setText(String.format(Locale.ROOT, "总距离 %.1f m   时长 %.0f s",
                service.distanceMeters(), service.durationSeconds()));
    }

    /** 格式化一个可能为 NaN 的小数。 */
    private static String fmt(double value) {
        /*
            GpsPoint 中未知的高度、HDOP、速度、航向使用 Double.NaN 表示，
            直接格式化成文字会显示 "NaN"，对用户不友好，所以 NaN → “—”。
            其他有效数统一格式化为 1 位小数；Locale.ROOT 保证小数点是 "."。
        */
        return Double.isNaN(value) ? "—" : String.format(Locale.ROOT, "%.1f", value);
    }

    /** 显示错误对话框。 */
    private void showError(String title, Exception e) {
        /*
            统一的错误提示：
                Alert.AlertType.ERROR 表示错误图标；
                setTitle("错误") 是窗口标题；
                setHeaderText(title) 是主要说明，例如“加载文件失败”“导出失败”“打开串口失败”；
                setContentText(e.getMessage()) 显示具体异常信息；
                showAndWait() 是模态对话框，用户点“确定”后才返回。

            当前调用场景：无法创建轨迹文件、加载文件/CSV失败、导出CSV失败、打开串口失败。
            注意：串口后台线程的普通读取错误不走这里，而是在 FX 线程直接改状态栏文字，
            避免在后台线程弹 Alert。
        */
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("错误");
        alert.setHeaderText(title);
        alert.setContentText(e.getMessage());
        alert.showAndWait();
    }

    /** 退出时关闭串口和存储。 */
    private void shutdown() {
        /*
            程序退出前的统一清理，调用场景：
                ① stage.setOnCloseRequest(event -> shutdown())：用户点窗口关闭按钮；
                ② PauseTransition 的 --autoclose 计时到了；
                ③ stop()：JavaFX 在退出时回调的 Application 生命周期方法，还会再调用一次 shutdown()。

            清理顺序：
                stopPlayback()  → 停止 AnimationTimer，防止退出前还在回调 onAnimation；
                closeSerial()    → 若串口开着，先置 null 再关闭端口，串口线程会退出；
                service.close()  → 调用 GpsTrackService.close() → store.close() → writer.close()；
                                    IOException 在退出清理时被忽略，不阻断退出；
                Platform.exit() → 请求 JavaFX 平台退出，随后触发 stop()。
        */
        stopPlayback();
        closeSerial();
        if (service != null) {
            try {
                service.close();
            } catch (IOException ignored) {
                // 退出时关闭失败不阻断程序
            }
        }
        Platform.exit();
    }

    /**
     * JavaFX 应用退出时的生命周期回调：再次执行 shutdown()，释放串口和 CSV 写入器。
     */
    @Override
    public void stop() {
        /*
            JavaFX Application 的 stop() 生命周期回调：平台即将退出时调用。
            再次调用 shutdown() 做同样的清理。由于 closeSerial()/CsvGpsStore.close()
            都是可重复调用的（writer==null 时不再关闭），重复执行不会出错。
        */
        shutdown();
    }
}
