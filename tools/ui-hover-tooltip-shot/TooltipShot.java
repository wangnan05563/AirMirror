import io.github.wangnan05563.airmirror.pc.PcIcon;
import io.github.wangnan05563.airmirror.pc.PcTheme;
import io.github.wangnan05563.airmirror.pc.PcUi;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.FlowLayout;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * T08730 悬浮提示取证（一次性工具，不属于仓库产物）：
 * 用真实的 PcTheme/PcUi/矢量图标起一个 Swing 窗口，鼠标悬停到「文件」按钮上截屏，
 * 把 Tooltip 窗口一并收进图片。
 */
public final class TooltipShot {

    public static void main(String[] args) throws Exception {
        String out = args.length > 0 ? args[0] : "t08730-hover-tooltip.png";
        PointerInfo before = MouseInfo.getPointerInfo();
        Point restore = before == null ? null : before.getLocation();

        SwingUtilities.invokeAndWait(() -> PcTheme.INSTANCE.install());

        JButton[] buttons = new JButton[7];
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 16));
        panel.setBackground(PcTheme.INSTANCE.getCard());

        buttons[0] = make(PcIcon.REFRESH, "刷新发现", "刷新：重新搜索局域网接收端");
        buttons[1] = make(PcIcon.TRASH, "忘记设备", "忘记：从最近设备里移除当前选择");
        buttons[2] = make(PcIcon.QR, "扫码配对", "扫码配对：用手机扫码建立配对");
        buttons[3] = make(PcIcon.WIZARD, "设置向导", "设置向导：三步检查网络与权限");
        buttons[4] = make(PcIcon.FOLDER, "文件", "文件：打开双栏文件传输");
        buttons[5] = make(PcIcon.PLAY, "开始投屏", "开始投屏（Enter）");
        buttons[6] = make(PcIcon.STOP, "停止投屏", "停止当前投屏");
        for (JButton b : buttons) {
            panel.add(b);
        }

        JFrame frame = new JFrame("AirMirror 图标按钮与悬浮提示");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setContentPane(panel);
        frame.pack();
        frame.setLocation(220, 220);
        frame.setVisible(true);
        frame.toFront();
        Thread.sleep(1200);

        JButton target = buttons[4];
        Point p = target.getLocationOnScreen();
        int cx = p.x + target.getWidth() / 2;
        int cy = p.y + target.getHeight() / 2;
        Robot robot = new Robot();
        robot.mouseMove(cx, cy);
        robot.delay(250);
        robot.mouseMove(cx + 1, cy);
        robot.delay(1500);

        Rectangle b = frame.getBounds();
        Rectangle shot = new Rectangle(b.x - 30, b.y - 24, b.width + 60, b.height + 120);
        BufferedImage image = robot.createScreenCapture(shot);
        ImageIO.write(image, "png", new File(out));
        System.out.println("CAPTURED " + image.getWidth() + "x" + image.getHeight() + " -> " + out);

        if (restore != null) {
            try {
                robot.mouseMove(restore.x, restore.y);
            } catch (Exception ignored) {
            }
        }
        frame.dispose();
        System.exit(0);
    }

    private static JButton make(PcIcon icon, String label, String tooltip) {
        JButton button = new JButton();
        PcUi.INSTANCE.iconAction(button, icon, label, tooltip, 17);
        return button;
    }
}
