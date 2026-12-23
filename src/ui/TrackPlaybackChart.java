package ui;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import model.GpsPoint;

import java.util.List;

/**
 * 轨迹回放画布。
 *
 * <p>用 Canvas 自己画：把经纬度先换算成“以轨迹中心为原点的米坐标”，
 * 再等比缩放到窗口里。这样 40 米的小范围轨迹也能看清楚。
 *
 * <p>整条轨迹用灰色虚线画出，已经回放到的部分用蓝色实线覆盖。
 */
/*
    这个类不依赖地图网页、网络或高德 Key，只靠 JavaFX 的 Canvas 把轨迹画出来。

    画布上每种颜色/标记的含义：
        灰色虚线：整条轨迹（points 中的全部点）
        蓝色实线：已经回放到的前 visibleCount 个点
        绿色 S ：起点 points.get(0)
        紫色 E ：终点 points.get(points.size()-1)
        红色圆点：当前位置 points.get(visibleCount-1)，只有 visibleCount > 0 才画
        左下角  ：比例尺；右上角 N↑ 指北；右下角显示“已回放 x / n 点”

    坐标转换的基本思路：
        1. 经纬度是角度，不能直接当像素；
        2. 先以轨迹中纬度/经度的平均值 midLat/midLon 为中心，
           用“1 度纬度约 111320 米，1 度经度约 111320*cos(纬度) 米”
           把相对经度差、纬度差换算成 x、y 方向的米数；
        3. 再找一个统一的比例 scale，把米坐标等比缩放成画布像素；
        4. Canvas 的 y 轴向下，而纬度越大（越往北）y 越大，
           所以 y 方向要取负号：centerY - yMeters * scale。

    线程：
        JavaFX 的 Canvas/GraphicsContext 只能在 JavaFX Application Thread 操作。
        Main 在 FX 线程调用 setPoints()/setVisibleCount()/showAll()；
        串口线程通过 Platform.runLater() 间接调用。
 */
public class TrackPlaybackChart extends Region {

    /** 实际绘图的画布。 */
    /* Canvas 是真正持有像素的控件；本类 Region 只是把 canvas 放进来，并跟随窗口改变大小。 */
    private final Canvas canvas = new Canvas();

    /** 全部轨迹点。 */
    /* 每次 setPoints() 用 List.copyOf() 保存只读快照，界面后续绘制不会被外部列表变化影响。 */
    private List<GpsPoint> points = List.of();

    /** 当前回放到的点数（0 表示还没开始）。 */
    /*
        visibleCount 是“显示前几个点”，不是下标。
        例如 visibleCount = 93 表示 points[0] 到 points[92] 已经回放，当前位置是 points[92]。
        setVisibleCount(count) 会把它限制在 0..points.size()。
    */
    private int visibleCount = 0;

    /** 创建空画布。 */
    /*
        构造时：
            1. 把 canvas 加进 Region 的子节点；
            2. 给一个最小和首选尺寸，布局管理器才有依据；
            3. 监听 Region 的宽、高变化，窗口缩放时调用 resizeCanvas() 同步 canvas 尺寸并重画。
        Region 的尺寸由父容器决定，Canvas 自身不会自动跟着变，所以需要手动同步。
    */
    public TrackPlaybackChart() {
        getChildren().add(canvas);
        setMinSize(300, 300);
        setPrefSize(800, 600);
        widthProperty().addListener((obs, oldValue, newValue) -> resizeCanvas());
        heightProperty().addListener((obs, oldValue, newValue) -> resizeCanvas());
    }

    /**
     * 设置整条轨迹并回到起点。
     *
     * @param newPoints 轨迹点
     */
    /*
        List.copyOf(newPoints)：复制出只读快照，避免调用者后续改原列表影响画布。
        visibleCount = 0：换轨迹后还没开始播放。
        redraw()：立刻把新的完整灰色轨迹画出来。
    */
    public void setPoints(List<GpsPoint> newPoints) {
        this.points = List.copyOf(newPoints);
        this.visibleCount = 0;
        redraw();
    }

    /**
     * 设置已经回放到的点数。
     *
     * @param count 0..points.size()
     */
    /*
        回放时 Main.onAnimation() 会传入 index + 1：
            最后显示的下标是 index，包含 index 在内一共 index + 1 个点。
        Math.max(0, Math.min(count, points.size())) 把越界值拉回有效范围：
            负数按 0 处理，超过总点数按总点数处理。
    */
    public void setVisibleCount(int count) {
        this.visibleCount = Math.max(0, Math.min(count, points.size()));
        redraw();
    }

    /** 显示整条轨迹（不播放时用）。 */
    /*
        串口实时模式下，每收到一个新点就把 points 设成全部点并 showAll()，
        这样蓝线会一直画到最新点，而不是只显示回放进度。
        文件回放时则用 setVisibleCount() 控制蓝线长度。
    */
    public void showAll() {
        this.visibleCount = points.size();
        redraw();
    }

    /** @return 当前回放到的点数 */
    /*
        Main.updateCount() 用 getVisibleCount() 显示“点数 x / 总数”，
        pause() 还用 (getVisibleCount() - 1) 还原当前点的下标。
    */
    public int getVisibleCount() {
        return visibleCount;
    }

    /**
     * Region 布局子节点时调用：让 Canvas 的实际宽高跟随 Region，再重画。
     */
    /*
        仅仅监听 width/height 变化有时在首次布局前发生；layoutChildren() 是 JavaFX 的
        布局回调，在这里再调用 resizeCanvas() 可以保证窗口大小变化后画布尺寸正确。
    */
    @Override
    protected void layoutChildren() {
        resizeCanvas();
    }

    /** 窗口大小变化时同步画布尺寸并重画。 */
    /*
        setWidth/setHeight 改变 Canvas 的像素尺寸，随后 redraw() 重新计算比例和所有图形。
        注意：设置 Canvas 宽高会清空画布，因此设置完必须重画。
    */
    private void resizeCanvas() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        redraw();
    }

    /** 重画画布。 */
    /*
        这是绘制的主流程，按固定顺序逐层覆盖：
            背景/边框 → 空轨迹提示 → 坐标范围 → 网格 → 灰色全程线
            → 蓝色已回放线 → 起点/终点 → 当前位置红点 → 指北/比例尺/进度

        坐标数值说明：
            midLat、midLon：轨迹包围盒中心，作为相对坐标原点；
            metersPerLat = 111320：1 度纬度大约多少米（地球半径近似值）；
            metersPerLon = 111320 * cos(radians(midLat))：同一纬度圈上 1 度经度对应的米数，
                纬度越高，经度圈越小，所以乘 cos；
            spanX/spanY：轨迹在 x、y 方向的米数范围，用 Math.max(..., 10.0) 保证至少 10 m，
                否则只有一个点或一条直线时，除以 0 会得到无穷大；
            padding = 40：四周留 40 像素空白，避免 S/E/比例尺碰到边框；
            scale = min((width-2*padding)/spanX, (height-2*padding)/spanY)：
                取两个方向可容纳比例的较小值，保证轨迹完整且横纵等比，不会被拉伸变形。
    */
    private void redraw() {
        double width = canvas.getWidth();
        double height = canvas.getHeight();
        if (width < 20 || height < 20) {
            return;
        }

        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, width, height);

        // 浅色背景和细边框，让空白区域清楚可见
        g.setFill(Color.web("#fbfbfb"));
        g.fillRect(0, 0, width, height);
        g.setStroke(Color.web("#d0d0d0"));
        g.strokeRect(0.5, 0.5, width - 1, height - 1);

        if (points.isEmpty()) {
            // 没有点时只显示提示，不要继续计算包围盒（points.get(0) 会越界）
            g.setFill(Color.web("#666666"));
            g.setFont(Font.font(14));
            g.fillText("还没有轨迹点：请打开 data/demo.nmea 或连接串口", 24, height / 2);
            return;
        }

        // 轨迹包围盒：找出最小/最大的经度和纬度
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (GpsPoint p : points) {
            minLat = Math.min(minLat, p.getLat());
            maxLat = Math.max(maxLat, p.getLat());
            minLon = Math.min(minLon, p.getLon());
            maxLon = Math.max(maxLon, p.getLon());
        }
        double midLat = (minLat + maxLat) / 2.0;
        double midLon = (minLon + maxLon) / 2.0;
        double metersPerLat = 111_320.0;
        double metersPerLon = 111_320.0 * Math.cos(Math.toRadians(midLat));
        double spanX = Math.max((maxLon - minLon) * metersPerLon, 10.0);
        double spanY = Math.max((maxLat - minLat) * metersPerLat, 10.0);

        double padding = 40;
        double scale = Math.min((width - 2 * padding) / spanX,
                (height - 2 * padding) / spanY);
        double centerX = width / 2.0;
        double centerY = height / 2.0;

        // 网格：把画布横向、纵向各 5 等分，作为背景参考线
        g.setStroke(Color.web("#eeeeee"));
        g.setLineWidth(1);
        for (int i = 1; i < 5; i++) {
            double x = width * i / 5.0;
            double y = height * i / 5.0;
            g.strokeLine(x, 0, x, height);
            g.strokeLine(0, y, width, y);
        }

        // 整条轨迹：灰色虚线。drawPolyline 的第二个参数 points.size() 表示画全部点
        g.setStroke(Color.web("#bdbdbd"));
        g.setLineWidth(2);
        g.setLineDashes(5, 5);
        drawPolyline(g, points.size(), centerX, centerY, midLat, midLon,
                metersPerLat, metersPerLon, scale);
        g.setLineDashes();   // 恢复实线设置，否则后面的蓝线/圆也会受虚线影响

        // 已经回放的部分：蓝色实线，只画前 visibleCount 个点
        if (visibleCount >= 2) {
            g.setStroke(Color.web("#1f77b4"));
            g.setLineWidth(3);
            drawPolyline(g, visibleCount, centerX, centerY, midLat, midLon,
                    metersPerLat, metersPerLon, scale);
        }

        // 起点：绿色圆点 + 字母 S
        GpsPoint first = points.get(0);
        double[] start = project(first, centerX, centerY, midLat, midLon,
                metersPerLat, metersPerLon, scale);
        g.setFill(Color.web("#2e7d32"));
        g.fillOval(start[0] - 5, start[1] - 5, 10, 10);
        g.setFill(Color.web("#2e7d32"));
        g.setFont(Font.font(12));
        g.fillText("S", start[0] + 6, start[1] - 6);

        // 终点：紫色小圆点 + 字母 E
        GpsPoint last = points.get(points.size() - 1);
        double[] end = project(last, centerX, centerY, midLat, midLon,
                metersPerLat, metersPerLon, scale);
        g.setFill(Color.web("#6a1b9a"));
        g.fillOval(end[0] - 4, end[1] - 4, 8, 8);
        g.fillText("E", end[0] + 6, end[1] - 6);

        // 当前位置：红色圆点，带白色边框，visibleCount > 0 才画
        if (visibleCount > 0) {
            GpsPoint current = points.get(visibleCount - 1);
            double[] cur = project(current, centerX, centerY, midLat, midLon,
                    metersPerLat, metersPerLon, scale);
            g.setFill(Color.web("#e53935"));
            g.fillOval(cur[0] - 7, cur[1] - 7, 14, 14);
            g.setStroke(Color.WHITE);
            g.setLineWidth(1.5);
            g.strokeOval(cur[0] - 7, cur[1] - 7, 14, 14);
        }

        // 指北箭头：Canvas 的 y 轴向下，向上就是北方
        g.setFill(Color.web("#444444"));
        g.setFont(Font.font(12));
        g.fillText("N ↑", width - 50, 24);

        /*
            左下角比例尺：
            1 像素对应 1/scale 米（因为 scale 是“像素/米”）；
            niceLength(100像素对应的米数) 选一个 1、2、5×10^n 的“整”长度；
            barPixels = barMeters / metersPerPixel 就是这段比例尺需要画多长像素。
        */
        double metersPerPixel = 1.0 / scale;
        double barMeters = niceLength(metersPerPixel * 100);
        double barPixels = barMeters / metersPerPixel;
        double barX = 20;
        double barY = height - 20;
        g.setStroke(Color.web("#444444"));
        g.setLineWidth(2);
        g.strokeLine(barX, barY, barX + barPixels, barY);
        g.strokeLine(barX, barY - 4, barX, barY + 4);
        g.strokeLine(barX + barPixels, barY - 4, barX + barPixels, barY + 4);
        g.setFill(Color.web("#444444"));
        g.fillText(String.format("%.0f m", barMeters), barX, barY - 8);

        // 右下角：回放进度
        g.fillText("已回放 " + visibleCount + " / " + points.size() + " 点",
                width - 150, height - 16);
    }

    /** 把前 count 个点画成折线。 */
    /*
        count 是“用前几个点”，不是下标。
        count < 2 时不画，因为至少要有两个点才能组成一条线段。
        每轮用第 i-1 个点和第 i 个点分别投影，再用 GraphicsContext.strokeLine() 连起来。
        这里不负责设置颜色/线宽，由调用者 redraw() 先设置好灰色虚线或蓝色实线。
    */
    private void drawPolyline(GraphicsContext g, int count, double centerX, double centerY,
                              double midLat, double midLon, double metersPerLat,
                              double metersPerLon, double scale) {
        if (count < 2) {
            return;
        }
        for (int i = 1; i < count; i++) {
            double[] a = project(points.get(i - 1), centerX, centerY, midLat, midLon,
                    metersPerLat, metersPerLon, scale);
            double[] b = project(points.get(i), centerX, centerY, midLat, midLon,
                    metersPerLat, metersPerLon, scale);
            g.strokeLine(a[0], a[1], b[0], b[1]);
        }
    }

    /** 经纬度 → 画布像素。 */
    /*
        步骤：
            1. 经度差 → 东西方向米数：xMeters = (lon - midLon) * metersPerLon
            2. 纬度差 → 南北方向米数：yMeters = (lat - midLat) * metersPerLat
            3. 乘同一个 scale 转成像素，再以 centerX/centerY 为中心加上偏移。
        返回的 double[] 中：下标 0 是画布 x（横向像素），下标 1 是画布 y（纵向像素）。
        注意 y 的符号：纬度越大（越靠北）的点，在屏幕上的 y 应该越小（越靠上），
        所以用 centerY - yMeters * scale。
    */
    private static double[] project(GpsPoint p, double centerX, double centerY,
                                    double midLat, double midLon, double metersPerLat,
                                    double metersPerLon, double scale) {
        double xMeters = (p.getLon() - midLon) * metersPerLon;
        double yMeters = (p.getLat() - midLat) * metersPerLat;
        return new double[]{centerX + xMeters * scale, centerY - yMeters * scale};
    }

    /** 选一个“好看”的比例尺长度（1/2/5 × 10^n）。 */
    /*
        地图比例尺一般取 1、2、5 乘以 10 的整数次幂，而不是随便一个小数。
        例如传入 23 米：
            exp = floor(log10(23)) = 1，base = 10，f = 23/10 = 2.3；
            f 在 [1.5, 3.5) 之间，返回 2*10 = 20 米。
        这样左下角会显示“20 m”，长度直观。
    */
    private static double niceLength(double meters) {
        if (meters <= 0) {
            return 1;
        }
        double exp = Math.floor(Math.log10(meters));
        double base = Math.pow(10, exp);
        double f = meters / base;
        if (f < 1.5) {
            return base;
        } else if (f < 3.5) {
            return 2 * base;
        } else if (f < 7.5) {
            return 5 * base;
        } else {
            return 10 * base;
        }
    }
}
