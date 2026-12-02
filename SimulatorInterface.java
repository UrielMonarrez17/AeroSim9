
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Random;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

// Ventana y Canvas principal del aeropuerto
public class SimulatorInterface extends Canvas implements Runnable {

    private static final String ASSETS_DIR = "assets";

    private SecurityArea securityArea;
    private ControlTower localTower;
    private ControlTower remoteTower;
    private List<Client> clients = new ArrayList<>();
    private List<Police> policeList = new ArrayList<>();
    private List<Airplane> airplanes = new ArrayList<>();
    private final Map<Airplane, Integer> runwaySlots = new HashMap<>();

    private BufferedImage imgClient;
    private BufferedImage imgTerrorist;
    private BufferedImage imgPolice;
    private BufferedImage imgAirplane;
    private BufferedImage imgControlTower;
    private BufferedImage imgCarBlue;
    private BufferedImage imgCarRed;
    private BufferedImage imgCarSilver;
    private BufferedImage imgCarYellow;
    private BufferedImage backBuffer;

    private final Map<String, float[]> agentPositions = new HashMap<>();
    private final Map<String, PatrolWalker> policeWalkers = new HashMap<>();
    private final Map<String, Float> planeAngles = new HashMap<>();
    private final Map<String, Float> planeProgress = new HashMap<>();
    private final float[] movingCarX = {80f, 340f, 610f};
    private final int[] movingCarPause = {0, 0, 0};
    private final Random animRng = new Random(19);

    private int animTick = 0;
    private volatile String clockText = "06:00 hrs | Turno #1";
    private volatile int currentShiftNumber = 1;
    private volatile int hoursInCurrentShift = 0;

    private JFrame canvasFrame;
    private final JLabel lblClock = new JLabel();
    private final JLabel lblSignalBanner = new JLabel("Señal Policial: Patrullando sala de espera...");
    private volatile boolean running = false;
    private Thread canvasThread;

    // Estado de patrullaje por pasillos de cada policia
    private static class PatrolWalker {

        float x, y;
        float targetX, targetY;
        int aisleRow;
        int aisleCol; // 0 = izquierdo, 1 = central, 2 = derecho
        boolean horizontalStep = true;
        int inspectPauseTicks = 0;
        int inspectCooldown = 0;
        float inspectTargetX, inspectTargetY;
        boolean initialized = false;
    }

    public SimulatorInterface() {
        this.setBackground(new Color(45, 74, 48));
        this.setPreferredSize(new Dimension(860, 660));
        ensureAndLoadPngAssets();
    }

    // Conexion con todos los agentes
    public void bindSimulation(SecurityArea securityArea, ControlTower localTower,
            List<Client> clients, List<Police> policeList) {
        bindSimulation(securityArea, localTower, null, clients, policeList, new ArrayList<>());
    }

    public void bindSimulation(SecurityArea securityArea, ControlTower localTower, ControlTower remoteTower,
            List<Client> clients, List<Police> policeList, List<Airplane> airplanes) {
        this.securityArea = securityArea;
        this.localTower = localTower;
        this.remoteTower = remoteTower;
        this.clients = clients != null ? clients : new ArrayList<>();
        this.policeList = policeList != null ? policeList : new ArrayList<>();
        this.airplanes = airplanes != null ? airplanes : new ArrayList<>();
        this.agentPositions.clear();
        this.policeWalkers.clear();
        this.planeAngles.clear();
        this.planeProgress.clear();
        repaint();
    }

    // Ventana del Canvas y su hilo de ejecucion
    public void startCanvasWindowThread(int x, int y, int width, int height,
            Runnable onWindowClose) {
        canvasFrame = new JFrame("AeroSim9 - Simulador Gráfico de Aeropuerto");
        canvasFrame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        canvasFrame.setLayout(new BorderLayout(0, 0));

        JPanel topBar = new JPanel(new BorderLayout(10, 2));
        topBar.setBackground(new Color(15, 23, 42));
        topBar.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 12));

        lblClock.setForeground(new Color(56, 189, 248));
        lblClock.setFont(new Font("SansSerif", Font.BOLD, 13));
        lblClock.setText(clockText);

        lblSignalBanner.setForeground(new Color(250, 204, 21));
        lblSignalBanner.setFont(new Font("SansSerif", Font.BOLD, 11));

        topBar.add(lblClock, BorderLayout.WEST);
        topBar.add(lblSignalBanner, BorderLayout.EAST);

        canvasFrame.add(topBar, BorderLayout.NORTH);
        canvasFrame.add(this, BorderLayout.CENTER);
        canvasFrame.setBounds(x, y, width, height);

        canvasFrame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (onWindowClose != null) {
                    onWindowClose.run();
                }
            }
        });

        running = true;
        canvasFrame.setVisible(true);
        canvasThread = new Thread(this, "Thread-Canvas-SimulatorInterface");
        canvasThread.setDaemon(true);
        canvasThread.start();
    }

    public void stopCanvasWindowThread() {
        running = false;
        if (canvasThread != null) {
            canvasThread.interrupt();
        }
        if (canvasFrame != null) {
            SwingUtilities.invokeLater(() -> canvasFrame.dispose());
        }
    }

    @Override
    public void run() {
        try {
            while (running && !Thread.currentThread().isInterrupted()) {
                stepAnimation();
                if (securityArea != null) {
                    String sig = securityArea.getLastSuspectSignal();
                    SwingUtilities.invokeLater(() -> lblSignalBanner.setText(sig));
                }
                Thread.sleep(50);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void setClockText(String clockText) {
        this.clockText = clockText;
        SwingUtilities.invokeLater(() -> lblClock.setText(clockText));
    }

    public void setShiftProgress(int shiftNumber, int hoursElapsed) {
        this.currentShiftNumber = shiftNumber;
        this.hoursInCurrentShift = Math.max(0, Math.min(8, hoursElapsed));
    }

    public void stepAnimation() {
        animTick++;
        updateDropOffTraffic();
        repaint();
    }

    // Movimiento de autos en la avenida de entrada
    private void updateDropOffTraffic() {
        int w = Math.max(getWidth(), 780);
        int dropZoneMin = (int) (w * 0.36);
        int dropZoneMax = (int) (w * 0.60);
        boolean hasArriving = clients.stream().anyMatch(c -> c.getStatus() == Client.Status.ARRIVING);

        for (int i = 0; i < movingCarX.length; i++) {
            if (movingCarPause[i] > 0) {
                movingCarPause[i]--;
                continue;
            }
            float speed = 2.1f + (i % 2) * 0.5f;
            float nextX = movingCarX[i] + speed;

            boolean blockedByAhead = false;
            for (int j = 0; j < movingCarX.length; j++) {
                if (i == j) {
                    continue;
                }
                float dist = movingCarX[j] - movingCarX[i];
                if (dist > 0 && dist < 88) {
                    blockedByAhead = true;
                    break;
                }
            }
            if (!blockedByAhead) {
                movingCarX[i] = nextX;
                if (hasArriving && movingCarX[i] >= dropZoneMin + i * 28 && movingCarX[i] <= dropZoneMin + i * 28 + 3) {
                    movingCarPause[i] = 35;
                } else if (!hasArriving && movingCarX[i] >= dropZoneMax - 20 && movingCarX[i] <= dropZoneMax - 17 && i == 0) {
                    movingCarPause[i] = 20;
                }
            }
            if (movingCarX[i] > w + 60) {
                movingCarX[i] = -70f;
            }
        }
    }

    // Carga y generacion de sprites PNG
    public final void ensureAndLoadPngAssets() {
        File dir = new File(ASSETS_DIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        imgClient = loadOrCreatePng(new File(dir, "client.png"), "CLIENT");
        imgTerrorist = loadOrCreatePng(new File(dir, "terrorist.png"), "TERRORIST");
        imgPolice = loadOrCreatePng(new File(dir, "police.png"), "POLICE");
        imgAirplane = loadOrCreatePng(new File(dir, "airplane.png"), "AIRPLANE");
        imgControlTower = loadOrCreatePng(new File(dir, "control_tower.png"), "CONTROL_TOWER");
        imgCarBlue = loadOrCreatePng(new File(dir, "car.png"), "CAR_BLUE");
        imgCarRed = generateCarPng(new Color(220, 38, 38));
        imgCarSilver = generateCarPng(new Color(148, 163, 184));
        imgCarYellow = generateCarPng(new Color(234, 179, 8));
    }

    private BufferedImage loadOrCreatePng(File file, String type) {
        if (file.exists()) {
            try {
                BufferedImage loaded = ImageIO.read(file);
                if (loaded != null) {
                    return loaded;
                }
            } catch (IOException ignored) {
            }
        }
        BufferedImage generated = generateSpritePng(type);
        try {
            ImageIO.write(generated, "png", file);
        } catch (IOException ignored) {
        }
        return generated;
    }

    private BufferedImage generateSpritePng(String type) {
        if ("AIRPLANE".equals(type)) {
            return generateAirplanePng();
        }
        if ("CAR_BLUE".equals(type)) {
            return generateCarPng(new Color(37, 99, 235));
        }
        if ("CONTROL_TOWER".equals(type)) {
            return generateTowerIconPng();
        }

        int size = 64;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(new Color(15, 23, 42, 65));
        g2.fillOval(14, 50, 34, 10);

        if ("CLIENT".equals(type)) {
            g2.setColor(new Color(37, 99, 235));
            g2.fillRoundRect(16, 25, 24, 28, 10, 10);
            g2.setColor(new Color(147, 197, 253));
            g2.fillRoundRect(22, 26, 12, 10, 4, 4);
            g2.setColor(new Color(253, 224, 171));
            g2.fillOval(18, 6, 20, 20);
            g2.setColor(new Color(30, 58, 138));
            g2.fillArc(17, 5, 22, 13, 0, 180);
            g2.setColor(new Color(180, 83, 9));
            g2.fillRoundRect(42, 32, 15, 20, 4, 4);
            g2.setColor(new Color(217, 119, 6));
            g2.drawLine(45, 35, 45, 49);
            g2.drawLine(53, 35, 53, 49);
            g2.setColor(new Color(51, 65, 85));
            g2.setStroke(new BasicStroke(2f));
            g2.drawRect(46, 25, 6, 7);
        } else if ("TERRORIST".equals(type)) {
            g2.setColor(new Color(185, 28, 28));
            g2.fillRoundRect(16, 25, 24, 28, 10, 10);
            g2.setColor(new Color(245, 208, 169));
            g2.fillOval(18, 6, 20, 20);
            g2.setColor(new Color(24, 24, 27));
            g2.fillArc(16, 4, 24, 14, 0, 180);
            g2.fillRoundRect(20, 13, 16, 5, 2, 2);
            g2.setColor(new Color(127, 29, 29));
            g2.fillRoundRect(41, 32, 17, 20, 4, 4);
            g2.setColor(new Color(250, 204, 21));
            g2.setFont(new Font("SansSerif", Font.BOLD, 15));
            g2.drawString("!", 47, 48);
        } else {
            g2.setColor(new Color(15, 23, 42));
            g2.fillRoundRect(15, 25, 28, 30, 10, 10);
            g2.setColor(new Color(59, 130, 246));
            g2.fillRect(15, 28, 7, 4);
            g2.fillRect(36, 28, 7, 4);
            g2.setColor(new Color(253, 224, 171));
            g2.fillOval(19, 8, 20, 20);
            g2.setColor(new Color(30, 64, 175));
            g2.fillRoundRect(15, 3, 28, 8, 4, 4);
            g2.setColor(Color.BLACK);
            g2.fillRect(17, 9, 24, 3);
            g2.setColor(new Color(250, 204, 21));
            g2.fillOval(33, 33, 8, 9);
            g2.fillOval(27, 5, 5, 5);
        }
        g2.dispose();
        return img;
    }

    private BufferedImage generateAirplanePng() {
        int w = 128, h = 96;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        Polygon wings = new Polygon(
                new int[]{74, 46, 36, 56, 56, 36, 46, 74},
                new int[]{42, 6, 8, 42, 54, 88, 90, 54}, 8);
        g2.setColor(new Color(203, 213, 225));
        g2.fillPolygon(wings);
        g2.setColor(new Color(100, 116, 139));
        g2.setStroke(new BasicStroke(1.4f));
        g2.drawPolygon(wings);

        g2.setColor(new Color(71, 85, 105));
        g2.fillRoundRect(54, 24, 18, 9, 4, 4);
        g2.fillRoundRect(54, 63, 18, 9, 4, 4);
        g2.setColor(new Color(226, 232, 240));
        g2.fillRoundRect(58, 26, 12, 5, 3, 3);
        g2.fillRoundRect(58, 65, 12, 5, 3, 3);

        Polygon tailWings = new Polygon(
                new int[]{28, 12, 8, 20, 20, 8, 12, 28},
                new int[]{44, 28, 30, 44, 52, 66, 68, 52}, 8);
        g2.setColor(new Color(37, 99, 235));
        g2.fillPolygon(tailWings);
        g2.setColor(new Color(30, 58, 138));
        g2.drawPolygon(tailWings);

        g2.setColor(Color.WHITE);
        g2.fill(new RoundRectangle2D.Float(14, 39, 102, 18, 24, 18));
        g2.setColor(new Color(148, 163, 184));
        g2.draw(new RoundRectangle2D.Float(14, 39, 102, 18, 24, 18));

        g2.setColor(new Color(37, 99, 235));
        g2.fillRect(24, 46, 76, 4);
        g2.setColor(new Color(15, 23, 42));
        g2.fillArc(96, 42, 16, 12, -70, 140);
        g2.setColor(new Color(29, 78, 216));
        g2.fillRoundRect(10, 46, 18, 4, 3, 3);

        g2.dispose();
        return img;
    }

    private BufferedImage generateCarPng(Color bodyColor) {
        int w = 64, h = 36;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(new Color(0, 0, 0, 65));
        g2.fillRoundRect(5, 6, 56, 26, 10, 10);
        g2.setColor(bodyColor);
        g2.fillRoundRect(4, 4, 54, 24, 10, 10);
        g2.setColor(bodyColor.darker());
        g2.setStroke(new BasicStroke(1.3f));
        g2.drawRoundRect(4, 4, 54, 24, 10, 10);
        g2.setColor(new Color(30, 41, 59));
        g2.fillRoundRect(34, 7, 11, 18, 4, 4);
        g2.fillRoundRect(13, 8, 8, 16, 3, 3);
        g2.setColor(bodyColor.brighter());
        g2.fillRoundRect(20, 8, 16, 16, 4, 4);
        g2.setColor(new Color(254, 240, 138));
        g2.fillOval(54, 6, 4, 5);
        g2.fillOval(54, 21, 4, 5);
        g2.setColor(new Color(239, 68, 68));
        g2.fillRect(3, 7, 2, 5);
        g2.fillRect(3, 20, 2, 5);

        g2.dispose();
        return img;
    }

    private BufferedImage generateTowerIconPng() {
        int size = 64;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(new Color(51, 65, 85));
        g2.fillOval(6, 6, 52, 52);
        g2.setColor(new Color(56, 189, 248));
        g2.fillOval(12, 12, 40, 40);
        g2.setColor(new Color(15, 23, 42));
        g2.fillOval(22, 22, 20, 20);
        g2.setColor(new Color(74, 222, 128));
        g2.setStroke(new BasicStroke(2.5f));
        g2.drawLine(32, 32, 46, 18);

        g2.dispose();
        return img;
    }

    @Override
    public void update(Graphics g) {
        paint(g);
    }

    // Geometria del aeropuerto y cuadricula de asientos/pasillos de la Sala de Espera
    private static class AirportLayout {

        final int w, h;
        final int legendH = 34;
        final int usableH;
        // Franja superior: pista, rodaje, nodo remoto y torre
        final int airfieldH;
        final int runwayY, runwayH;
        final int taxiwayY, apronEndY;
        final int towerX, towerY, towerSize;
        final int remoteX, remoteY, remoteW, remoteH;
        // Franja media: edificio de la terminal
        final int termY, termH, termEndY;
        final int invX, invW, invH;
        final int detY, detH;
        final int waitX, waitW;
        final int rightX, rightW;
        final int gateY, gateH;
        final int restY, restH;
        final int jetwayX, jetwayW, jetwayTopY, jetwayBotY;
        // Bloques de bancas y pasillos reales de la Sala de Espera
        final int leftCarpetX, rightCarpetX, carpetW, carpetTopY, carpetH;
        final int centerAisleX;
        final int benchRows, seatsPerSide;
        final int[] seatRowY;
        final int[] aisleY;      // pasillos horizontales (encima y entre filas de bancas)
        final int[] aisleX;      // pasillos verticales (izq, central, der)
        final List<int[]> seatCoords = new ArrayList<>();
        // Franja inferior: acera, vialidad y estacionamiento
        final int extY, sidewalkH;
        final int roadY, roadH;
        final int parkY, parkH;

        AirportLayout(int w, int h) {
            this.w = w;
            this.h = h;
            this.usableH = h - legendH;

            this.airfieldH = (int) (usableH * 0.29);
            this.runwayY = 10;
            this.runwayH = Math.max(42, (int) (airfieldH * 0.35));
            this.taxiwayY = runwayY + runwayH + 12;
            this.apronEndY = airfieldH;

            this.towerSize = Math.min(80, Math.max(60, airfieldH - 22));
            this.towerX = w - towerSize - 16;
            this.towerY = 10;

            this.remoteX = 12;
            this.remoteY = taxiwayY + 6;
            this.remoteW = Math.min(196, (int) (w * 0.23));
            this.remoteH = 52;

            this.termY = apronEndY + 8;
            this.termH = (int) (usableH * 0.46);
            this.termEndY = termY + termH;

            int pad = 12;
            int innerW = w - pad * 2;
            this.invX = pad + 6;
            this.invW = (int) (innerW * 0.24);
            this.invH = (int) (termH * 0.62);
            this.detY = termY + invH + 6;
            this.detH = termH - invH - 12;

            this.waitX = invX + invW + 8;
            this.waitW = (int) (innerW * 0.48);

            this.rightX = waitX + waitW + 8;
            this.rightW = (w - pad - 6) - rightX;
            this.gateY = termY + 6;
            this.gateH = (int) (termH * 0.50);
            this.restY = gateY + gateH + 6;
            this.restH = termEndY - restY - 6;

            this.jetwayW = 28;
            this.jetwayX = rightX + rightW / 2 - jetwayW / 2;
            this.jetwayTopY = taxiwayY + 32;
            this.jetwayBotY = termY + 10;

            // Calculo de bloques de tapete, bancas y pasillos de patrullaje en Sala de Espera
            int sideCorridor = 22;
            int centerCorridor = 38;
            this.carpetTopY = termY + 42;
            int bottomClearance = 36; // espacio para arco detector de metales y pasillo inferior
            this.carpetH = Math.max(110, (termEndY - bottomClearance) - carpetTopY);
            this.carpetW = Math.max(84, (waitW - sideCorridor * 2 - centerCorridor) / 2);
            this.leftCarpetX = waitX + sideCorridor;
            this.rightCarpetX = leftCarpetX + carpetW + centerCorridor;
            this.centerAisleX = leftCarpetX + carpetW + centerCorridor / 2;

            this.aisleX = new int[]{
                waitX + sideCorridor / 2,
                centerAisleX,
                rightCarpetX + carpetW + sideCorridor / 2
            };

            this.benchRows = (carpetH >= 195) ? 3 : 2;
            this.seatsPerSide = Math.max(3, Math.min(5, (carpetW - 14) / 34));
            this.seatRowY = new int[benchRows];
            this.aisleY = new int[benchRows + 1];

            int rowBand = carpetH / benchRows;
            for (int r = 0; r < benchRows; r++) {
                this.aisleY[r] = carpetTopY + r * rowBand + 6;
                this.seatRowY[r] = carpetTopY + r * rowBand + Math.max(18, (rowBand - 24) / 2 + 8);
            }
            this.aisleY[benchRows] = Math.min(termEndY - 26, carpetTopY + carpetH + 8);

            // Coordenadas exactas de cada asiento (izq y der por fila)
            int seatStep = (carpetW - 14) / seatsPerSide;
            for (int r = 0; r < benchRows; r++) {
                for (int s = 0; s < seatsPerSide; s++) {
                    seatCoords.add(new int[]{leftCarpetX + 8 + s * seatStep + seatStep / 2, seatRowY[r] + 10});
                }
                for (int s = 0; s < seatsPerSide; s++) {
                    seatCoords.add(new int[]{rightCarpetX + 8 + s * seatStep + seatStep / 2, seatRowY[r] + 10});
                }
            }

            this.extY = termEndY;
            int extH = usableH - extY;
            this.sidewalkH = Math.max(34, (int) (extH * 0.27));
            this.roadY = extY + sidewalkH;
            this.roadH = Math.max(38, (int) (extH * 0.33));
            this.parkY = roadY + roadH;
            this.parkH = Math.max(40, usableH - parkY);
        }
    }

    // Dibujo principal del Canvas
    @Override
    public void paint(Graphics g) {
        int w = Math.max(getWidth(), 780);
        int h = Math.max(getHeight(), 580);
        if (backBuffer == null || backBuffer.getWidth() != w || backBuffer.getHeight() != h) {
            backBuffer = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        }
        Graphics2D g2 = backBuffer.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        AirportLayout L = new AirportLayout(w, h);

        drawAirfieldBackground(g2, L);
        drawTerminalBackground(g2, L);
        drawEntranceAndParkingBackground(g2, L);
        drawJetwayBridge(g2, L);
        drawRemoteCorridor(g2, L);
        drawControlTowerBuilding(g2, L);

        drawAirplanesAndSignals(g2, L);
        drawClientsAndPolice(g2, L);
        drawMovingDropOffCars(g2, L);
        drawLegendBar(g2, L);

        g2.dispose();
        g.drawImage(backBuffer, 0, 0, null);
    }

    // Fondo superior: cesped, pista de aterrizaje y calle de rodaje
    private void drawAirfieldBackground(Graphics2D g2, AirportLayout L) {
        g2.setColor(new Color(74, 124, 89));
        g2.fillRect(0, 0, L.w, L.apronEndY + 10);
        g2.setColor(new Color(82, 136, 98));
        for (int sx = 0; sx < L.w; sx += 36) {
            g2.fillRect(sx, 0, 18, L.apronEndY + 10);
        }

        g2.setColor(new Color(148, 163, 184));
        g2.fillRect(0, L.taxiwayY, L.w, L.apronEndY - L.taxiwayY + 10);
        g2.setColor(new Color(128, 144, 166));
        for (int tx = 0; tx < L.w; tx += 48) {
            g2.drawLine(tx, L.taxiwayY, tx, L.apronEndY + 8);
        }

        g2.setColor(new Color(250, 204, 21));
        g2.setStroke(new BasicStroke(2.2f));
        int yellowY = L.taxiwayY + 14;
        g2.drawLine(L.remoteX + L.remoteW + 14, yellowY, L.towerX - 18, yellowY);
        g2.drawLine(L.remoteX + L.remoteW + 40, yellowY, L.remoteX + L.remoteW + 40, L.runwayY + L.runwayH);
        g2.drawLine(L.jetwayX + L.jetwayW / 2, yellowY, L.jetwayX + L.jetwayW / 2, L.apronEndY);

        int dockCx = L.jetwayX + L.jetwayW / 2;
        g2.setColor(new Color(250, 204, 21, 180));
        g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{6, 4}, 0));
        g2.drawRoundRect(dockCx - 54, L.taxiwayY + 4, 108, Math.max(40, L.apronEndY - L.taxiwayY - 10), 10, 10);
        g2.setFont(new Font("SansSerif", Font.BOLD, 8));
        g2.setColor(new Color(254, 240, 138));
        g2.drawString("GATE A1", dockCx + 18, L.apronEndY - 3);

        int rwLeft = 10;
        int rwRight = L.towerX - 14;
        int rwW = Math.max(260, rwRight - rwLeft);
        g2.setColor(new Color(30, 41, 59));
        g2.fillRoundRect(rwLeft, L.runwayY, rwW, L.runwayH, 8, 8);
        g2.setColor(new Color(203, 213, 225));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawLine(rwLeft + 6, L.runwayY + 3, rwLeft + rwW - 6, L.runwayY + 3);
        g2.drawLine(rwLeft + 6, L.runwayY + L.runwayH - 3, rwLeft + rwW - 6, L.runwayY + L.runwayH - 3);

        g2.setColor(Color.WHITE);
        for (int k = 0; k < 4; k++) {
            int ky = L.runwayY + 6 + k * ((L.runwayH - 12) / 4);
            g2.fillRect(rwLeft + 10, ky, 16, 4);
            g2.fillRect(rwLeft + rwW - 26, ky, 16, 4);
        }

        g2.setFont(new Font("Monospaced", Font.BOLD, 12));
        g2.drawString("09", rwLeft + 34, L.runwayY + L.runwayH / 2 + 4);
        g2.drawString("27", rwLeft + rwW - 52, L.runwayY + L.runwayH / 2 + 4);

        g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{16, 12}, 0));
        int centerRwY = L.runwayY + L.runwayH / 2;
        g2.drawLine(rwLeft + 58, centerRwY, rwLeft + rwW - 58, centerRwY);

        boolean pulse = (animTick / 8) % 2 == 0;
        for (int lx = rwLeft + 24; lx < rwLeft + rwW - 20; lx += 38) {
            g2.setColor(pulse ? new Color(254, 240, 138) : new Color(251, 191, 36, 140));
            g2.fillOval(lx, L.runwayY - 3, 5, 5);
            g2.fillOval(lx, L.runwayY + L.runwayH - 2, 5, 5);
        }
    }

    // Corredor aereo del Agente Distribuido (Nodo Remoto TCP)
    private void drawRemoteCorridor(Graphics2D g2, AirportLayout L) {
        g2.setColor(new Color(30, 27, 75, 225));
        g2.fillRoundRect(L.remoteX, L.remoteY, L.remoteW, L.remoteH, 10, 10);
        g2.setColor(new Color(168, 85, 247));
        g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 0, new float[]{5, 3}, (animTick % 8)));
        g2.drawRoundRect(L.remoteX, L.remoteY, L.remoteW, L.remoteH, 10, 10);

        g2.setColor(new Color(216, 180, 254));
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        g2.drawString("NODO REMOTO (TCP)", L.remoteX + 8, L.remoteY + 14);

        int sent = localTower != null ? localTower.getFlightsSent() : 0;
        int recv = remoteTower != null ? remoteTower.getFlightsReceived() : 0;
        int held = remoteTower != null ? remoteTower.getFlightsHeld() : 0;
        int remRunway = remoteTower != null ? remoteTower.getPlanesOnRunway() : 0;
        int remCap = remoteTower != null ? remoteTower.getRunwayCapacity() : 1;

        g2.setColor(Color.WHITE);
        g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
        g2.drawString(String.format("Pista Remota: %d/%d | Env:%d Rec:%d", remRunway, remCap, sent, recv),
                L.remoteX + 8, L.remoteY + 29);
        g2.setColor(held > 0 ? new Color(252, 165, 165) : new Color(148, 163, 184));
        g2.drawString("Retenidos (WAIT): " + held, L.remoteX + 8, L.remoteY + 42);
    }

    // Torre de Control arriba a la derecha
    private void drawControlTowerBuilding(Graphics2D g2, AirportLayout L) {
        int tx = L.towerX;
        int ty = L.towerY;
        int ts = L.towerSize;
        int cx = tx + ts / 2;
        int cy = ty + ts / 2;

        g2.setColor(new Color(100, 116, 139));
        g2.fillRoundRect(tx - 6, ty - 4, ts + 12, ts + 30, 12, 12);
        g2.setColor(new Color(51, 65, 85));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(tx - 6, ty - 4, ts + 12, ts + 30, 12, 12);

        g2.setColor(new Color(15, 23, 42, 95));
        g2.fillOval(tx + 6, ty + 6, ts - 4, ts - 4);
        g2.setColor(new Color(15, 23, 42));
        g2.fillOval(tx + 2, ty + 2, ts - 4, ts - 4);
        g2.setColor(new Color(56, 189, 248, 180));
        g2.fillOval(tx + 6, ty + 6, ts - 12, ts - 12);
        g2.setColor(new Color(15, 23, 42));
        g2.fillOval(tx + 13, ty + 13, ts - 26, ts - 26);

        double radarAngle = (animTick * 7) % 360;
        g2.setColor(new Color(74, 222, 128, 110));
        g2.fill(new Arc2D.Double(tx + 14, ty + 14, ts - 28, ts - 28, -radarAngle, 48, Arc2D.PIE));
        double rad = Math.toRadians(radarAngle);
        g2.setColor(new Color(74, 222, 128));
        g2.setStroke(new BasicStroke(2f));
        g2.drawLine(cx, cy, cx + (int) (Math.cos(rad) * (ts / 2 - 14)), cy + (int) (Math.sin(rad) * (ts / 2 - 14)));

        ControlTower.Status tst = localTower != null ? localTower.getStatus() : ControlTower.Status.MONITORING;
        Color statusColor;
        switch (tst) {
            case AUTHORIZING_TAKEOFF:
                statusColor = new Color(250, 204, 21);
                break;
            case ASSIGNING_RUNWAY:
                statusColor = new Color(56, 189, 248);
                break;
            case HOLDING:
                statusColor = new Color(239, 68, 68);
                break;
            default:
                statusColor = new Color(34, 197, 94);
                break;
        }
        g2.setColor(statusColor);
        g2.fillOval(cx - 5, cy - 5, 10, 10);
        g2.setColor(Color.WHITE);
        g2.drawOval(cx - 5, cy - 5, 10, 10);

        int onRw = localTower != null ? localTower.getPlanesOnRunway() : 0;
        int rwCap = localTower != null ? localTower.getRunwayCapacity() : 3;
        g2.setColor(new Color(15, 23, 42, 235));
        g2.fillRoundRect(tx - 6, ty + ts - 2, ts + 12, 27, 8, 8);
        g2.setColor(Color.WHITE);
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.drawString("TORRE " + (localTower != null ? localTower.getCode() : "CDMX"), tx + 2, ty + ts + 9);
        g2.setColor(statusColor);
        g2.drawString("Pista " + onRw + "/" + rwCap + " " + shortTowerStatus(tst), tx + 1, ty + ts + 21);
    }

    // Edificio central de la Terminal: Investigacion, Sala de Espera, Puerta y Descanso
    private void drawTerminalBackground(Graphics2D g2, AirportLayout L) {
        int pad = 12;
        int termW = L.w - pad * 2;

        // Sombra y estructura base del edificio
        g2.setColor(new Color(15, 23, 42, 75));
        g2.fillRoundRect(pad + 4, L.termY + 4, termW, L.termH, 16, 16);

        g2.setColor(new Color(248, 250, 252));
        g2.fillRoundRect(pad, L.termY, termW, L.termH, 14, 14);

        // Baldosas de porcelanato claro en toda la terminal
        g2.setColor(new Color(226, 232, 240));
        g2.setStroke(new BasicStroke(1f));
        for (int gx = pad + 20; gx < pad + termW; gx += 20) {
            g2.drawLine(gx, L.termY + 4, gx, L.termEndY - 4);
        }
        for (int gy = L.termY + 20; gy < L.termEndY; gy += 20) {
            g2.drawLine(pad + 4, gy, pad + termW - 4, gy);
        }

        // Muros exteriores y ventanal panoramico superior
        g2.setColor(new Color(51, 65, 85));
        g2.setStroke(new BasicStroke(4f));
        g2.drawRoundRect(pad, L.termY, termW, L.termH, 14, 14);
        g2.setColor(new Color(56, 189, 248));
        g2.setStroke(new BasicStroke(3.5f));
        g2.drawLine(L.waitX + 14, L.termY, L.waitX + L.waitW - 14, L.termY);

        drawInvestigationAndDetentionRooms(g2, L);
        drawWaitingRoomInterior(g2, L);
        drawBoardingGateInterior(g2, L);
        drawPoliceBreakRoomInterior(g2, L);

        // Puertas corredizas de vidrio en la fachada inferior
        int doorW = 86;
        int doorX = L.centerAisleX - doorW / 2;
        g2.setColor(new Color(186, 230, 253));
        g2.fillRect(doorX, L.termEndY - 5, doorW, 9);
        g2.setColor(new Color(2, 132, 199));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRect(doorX, L.termEndY - 5, doorW / 2, 9);
        g2.drawRect(doorX + doorW / 2, L.termEndY - 5, doorW / 2, 9);
    }

    // Sala de Investigacion realista (cristal espejo, semaforo luminoso, mesa y lampara) + Celda
    private void drawInvestigationAndDetentionRooms(Graphics2D g2, AirportLayout L) {
        int rx = L.invX;
        int ry = L.termY + 6;
        int rw = L.invW;
        int rh = L.invH - 6;

        int invCap = securityArea != null ? securityArea.getInvestigationCapacity() : 2;
        int invOcc = securityArea != null ? securityArea.getInvestigationBufferAgents() : 0;
        int invQueue = securityArea != null ? securityArea.getWaitingForInvestigationCount() : 0;
        boolean hasActive = securityArea != null && (securityArea.getCurrentInvestigatingPolice() != null
                || securityArea.getCurrentQuestionedClient() != null);
        boolean signalPulse = securityArea != null
                && (System.currentTimeMillis() - securityArea.getLastSignalTimestamp() < 2400);

        // Piso oscuro de baldosa de cuarto de interrogatorio
        g2.setColor(new Color(51, 65, 85));
        g2.fillRoundRect(rx, ry, rw, rh, 10, 10);
        g2.setColor(new Color(71, 85, 105));
        g2.setStroke(new BasicStroke(1f));
        for (int tx = rx + 18; tx < rx + rw; tx += 18) {
            g2.drawLine(tx, ry + 32, tx, ry + rh - 4);
        }
        for (int ty = ry + 36; ty < ry + rh; ty += 18) {
            g2.drawLine(rx + 4, ty, rx + rw - 4, ty);
        }

        // Borde y muros del cuarto
        g2.setColor(signalPulse ? new Color(239, 68, 68) : new Color(30, 41, 59));
        g2.setStroke(new BasicStroke(2.5f));
        g2.drawRoundRect(rx, ry, rw, rh, 10, 10);

        // Cristal espejo unidireccional en la pared derecha hacia la Sala de Espera
        int glassY = ry + 40;
        int glassH = Math.max(46, rh - 76);
        g2.setColor(new Color(14, 116, 144));
        g2.fillRect(rx + rw - 5, glassY, 6, glassH);
        g2.setColor(new Color(125, 211, 252));
        g2.fillRect(rx + rw - 3, glassY + 4, 3, glassH - 8);
        // Puerta de acceso debajo del cristal espejo
        g2.setColor(new Color(148, 163, 184));
        g2.fillRect(rx + rw - 4, glassY + glassH + 6, 5, 20);

        // Cabecera superior oscura + SEMAFORO LUMINOSO REAL (1 o 2 focos segun capacidad)
        g2.setColor(new Color(15, 23, 42));
        g2.fillRoundRect(rx + 3, ry + 3, rw - 6, 30, 7, 7);

        g2.setColor(new Color(248, 250, 252));
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.drawString("SALA INVESTIGACIÓN", rx + 8, ry + 15);
        g2.setColor(new Color(148, 163, 184));
        g2.setFont(new Font("SansSerif", Font.PLAIN, 8));
        g2.drawString(String.format("Semáforo %d/%d | Cola: %d", invOcc, invCap, invQueue), rx + 8, ry + 27);

        // Caja del semaforo (focos rojo = ocupado, verde = libre)
        int semW = invCap == 2 ? 28 : 16;
        int semX = rx + rw - semW - 8;
        int semY = ry + 8;
        g2.setColor(new Color(30, 41, 59));
        g2.fillRoundRect(semX, semY, semW, 18, 5, 5);
        g2.setColor(new Color(100, 116, 139));
        g2.setStroke(new BasicStroke(1f));
        g2.drawRoundRect(semX, semY, semW, 18, 5, 5);
        for (int s = 0; s < invCap; s++) {
            boolean occupied = s < invOcc;
            g2.setColor(occupied ? new Color(239, 68, 68) : new Color(34, 197, 94));
            g2.fillOval(semX + 4 + s * 11, semY + 4, 9, 9);
            g2.setColor(new Color(255, 255, 255, 160));
            g2.fillOval(semX + 6 + s * 11, semY + 6, 3, 3);
        }

        // Baliza roja pulsante en la esquina si hay alerta o interrogatorio activo
        if (hasActive || signalPulse) {
            boolean blink = (animTick / 5) % 2 == 0;
            g2.setColor(blink ? new Color(239, 68, 68, 170) : new Color(239, 68, 68, 60));
            g2.fillOval(rx + rw - 24, ry + 34, 14, 14);
            g2.setColor(new Color(254, 202, 202));
            g2.fillOval(rx + rw - 20, ry + 38, 6, 6);
        }

        // Halo calido de lampara sobre la mesa cuando hay interrogatorio
        int midX = rx + rw / 2 - 2;
        int midY = ry + 36 + (rh - 54) / 2;
        if (hasActive) {
            RadialGradientPaint lampGlow = new RadialGradientPaint(
                    new Point2D.Float(midX, midY), 58f,
                    new float[]{0f, 1f},
                    new Color[]{new Color(254, 240, 138, 95), new Color(254, 240, 138, 0)});
            g2.setPaint(lampGlow);
            g2.fillOval(midX - 58, midY - 58, 116, 116);
        }

        // Sillas frente a frente (izquierda Policia, derecha Cliente)
        int tableW = 36;
        int tableH = Math.min(64, Math.max(46, rh - 82));
        int tableX = midX - tableW / 2;
        int tableY = midY - tableH / 2;

        // Silla Policia (izquierda)
        g2.setColor(new Color(30, 41, 59));
        g2.fillRoundRect(tableX - 24, midY - 12, 18, 24, 5, 5);
        g2.setColor(new Color(148, 163, 184));
        g2.drawRoundRect(tableX - 24, midY - 12, 18, 24, 5, 5);

        // Silla Cliente (derecha) o zona bloqueada si capacidad = 1
        if (invCap > 1) {
            g2.setColor(new Color(30, 41, 59));
            g2.fillRoundRect(tableX + tableW + 6, midY - 12, 18, 24, 5, 5);
            g2.setColor(new Color(148, 163, 184));
            g2.drawRoundRect(tableX + tableW + 6, midY - 12, 18, 24, 5, 5);
        } else {
            g2.setColor(new Color(239, 68, 68, 55));
            g2.fillRoundRect(tableX + tableW + 4, tableY, 34, tableH, 6, 6);
            g2.setColor(new Color(252, 165, 165));
            g2.setFont(new Font("SansSerif", Font.BOLD, 7));
            g2.drawString("CAP 1", tableX + tableW + 8, midY + 3);
        }

        // Mesa metalica de interrogatorio con expediente y lampara
        g2.setColor(new Color(15, 23, 42, 95));
        g2.fillRoundRect(tableX + 3, tableY + 3, tableW, tableH, 6, 6);
        g2.setColor(new Color(148, 163, 184));
        g2.fillRoundRect(tableX, tableY, tableW, tableH, 6, 6);
        g2.setColor(new Color(203, 213, 225));
        g2.fillRoundRect(tableX + 2, tableY + 2, tableW - 4, tableH - 4, 4, 4);
        g2.setColor(new Color(71, 85, 105));
        g2.drawRoundRect(tableX, tableY, tableW, tableH, 6, 6);

        // Carpeta / expediente sobre la mesa y lampara
        g2.setColor(new Color(217, 119, 6));
        g2.fillRect(tableX + 8, tableY + 10, 14, 18);
        g2.setColor(Color.WHITE);
        g2.fillRect(tableX + 10, tableY + 12, 10, 14);
        g2.setColor(hasActive ? new Color(250, 204, 21) : new Color(100, 116, 139));
        g2.fillOval(tableX + tableW - 14, tableY + tableH - 16, 10, 10);
        g2.setColor(new Color(30, 41, 59));
        g2.drawOval(tableX + tableW - 14, tableY + tableH - 16, 10, 10);

        // Etiquetas de roles abajo en la sala
        g2.setFont(new Font("SansSerif", Font.BOLD, 8));
        g2.setColor(new Color(147, 197, 253));
        g2.drawString("POLICÍA", rx + 10, ry + rh - 6);
        if (invCap > 1) {
            g2.setColor(new Color(252, 165, 165));
            g2.drawString("SOSPECHOSO", rx + rw - 68, ry + rh - 6);
        }

        // CUARTO DE DETENIDOS / CELDA (izquierda abajo)
        long processedCount = clients.stream().filter(c -> c.getStatus() == Client.Status.PROCESSED).count();
        g2.setColor(new Color(100, 116, 139));
        g2.fillRoundRect(L.invX, L.detY, L.invW, L.detH, 10, 10);
        g2.setColor(new Color(203, 213, 225));
        g2.fillRoundRect(L.invX + 3, L.detY + 20, L.invW - 6, L.detH - 23, 7, 7);

        // Banca metalica de celda pegada al fondo izquierdo
        g2.setColor(new Color(148, 163, 184));
        g2.fillRoundRect(L.invX + 8, L.detY + L.detH - 16, L.invW - 16, 10, 4, 4);
        g2.setColor(new Color(71, 85, 105));
        g2.drawRoundRect(L.invX + 8, L.detY + L.detH - 16, L.invW - 16, 10, 4, 4);

        // Reja metalica frontal en la parte superior de la celda
        g2.setColor(new Color(30, 41, 59));
        g2.fillRoundRect(L.invX + 2, L.detY + 2, L.invW - 4, 18, 6, 6);
        g2.setColor(new Color(71, 85, 105));
        g2.setStroke(new BasicStroke(2f));
        for (int bx = L.invX + 10; bx < L.invX + L.invW - 8; bx += 13) {
            g2.drawLine(bx, L.detY + 18, bx, L.detY + 27);
        }
        g2.setColor(new Color(30, 41, 59));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(L.invX, L.detY, L.invW, L.detH, 10, 10);

        g2.setColor(Color.WHITE);
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.drawString("CELDA DETENIDOS (" + processedCount + ")", L.invX + 8, L.detY + 14);
    }

    // Sala de Espera moderna: tapetes azules, pasillos de porcelanato, bancas y arco detector
    private void drawWaitingRoomInterior(Graphics2D g2, AirportLayout L) {
        int waitCap = securityArea != null ? securityArea.getCapacity() : 15;
        int waitOcc = securityArea != null ? Math.min(securityArea.getOccupancy(), waitCap) : 0;

        // Marco sutil de la Sala de Espera
        g2.setColor(new Color(241, 245, 249, 175));
        g2.fillRoundRect(L.waitX, L.termY + 6, L.waitW, L.termH - 12, 10, 10);
        g2.setColor(new Color(148, 163, 184));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawRoundRect(L.waitX, L.termY + 6, L.waitW, L.termH - 12, 10, 10);

        // Tapetes / alfombras azules suaves en los dos bloques de asientos (dejando pasillo central claro)
        g2.setColor(new Color(219, 234, 254, 210));
        g2.fillRoundRect(L.leftCarpetX - 4, L.carpetTopY + 10, L.carpetW + 8, L.carpetH - 12, 10, 10);
        g2.fillRoundRect(L.rightCarpetX - 4, L.carpetTopY + 10, L.carpetW + 8, L.carpetH - 12, 10, 10);
        g2.setColor(new Color(147, 197, 253));
        g2.setStroke(new BasicStroke(1.2f));
        g2.drawRoundRect(L.leftCarpetX - 4, L.carpetTopY + 10, L.carpetW + 8, L.carpetH - 12, 10, 10);
        g2.drawRoundRect(L.rightCarpetX - 4, L.carpetTopY + 10, L.carpetW + 8, L.carpetH - 12, 10, 10);

        // Guia direccional sutil en el pasillo central de patrullaje
        g2.setColor(new Color(191, 219, 254, 150));
        g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 0, new float[]{5, 5}, 0));
        g2.drawLine(L.centerAisleX, L.carpetTopY + 4, L.centerAisleX, L.termEndY - 30);

        // Pantalla digital de vuelos en la pared superior
        int boardW = Math.min(250, L.waitW - 56);
        int boardX = L.waitX + (L.waitW - boardW) / 2;
        g2.setColor(new Color(15, 23, 42));
        g2.fillRoundRect(boardX, L.termY + 10, boardW, 24, 7, 7);
        g2.setColor(new Color(51, 65, 85));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawRoundRect(boardX, L.termY + 10, boardW, 24, 7, 7);
        g2.setColor(new Color(250, 204, 21));
        g2.setFont(new Font("Monospaced", Font.BOLD, 10));
        String waitHeader = String.format("SALIDAS | SALA %d/%d (MAX %d)",
                waitOcc, waitCap, SecurityArea.MAX_WAITING_CAPACITY);
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(waitHeader, boardX + (boardW - fm.stringWidth(waitHeader)) / 2, L.termY + 26);

        // Dibujar bloques de bancas detalladas (respaldos, cojines, descansabrazos y mesitas)
        int seatStep = (L.carpetW - 14) / L.seatsPerSide;
        int seatW = Math.max(18, Math.min(26, seatStep - 6));
        for (int r = 0; r < L.benchRows; r++) {
            int sy = L.seatRowY[r];
            drawBenchBlock(g2, L.leftCarpetX + 6, sy, L.carpetW - 12, L.seatsPerSide, seatStep, seatW);
            drawBenchBlock(g2, L.rightCarpetX + 6, sy, L.carpetW - 12, L.seatsPerSide, seatStep, seatW);
        }

        // Arco detector de metales / filtro de acceso en la entrada inferior de la sala
        int archW = 64;
        int archX = L.centerAisleX - archW / 2;
        int archY = L.termEndY - 22;
        g2.setColor(new Color(203, 213, 225));
        g2.fillRoundRect(archX + 6, archY + 3, archW - 12, 11, 4, 4);
        g2.setColor(new Color(71, 85, 105));
        g2.fillRoundRect(archX, archY, 10, 15, 3, 3);
        g2.fillRoundRect(archX + archW - 10, archY, 10, 15, 3, 3);
        g2.setColor(new Color(148, 163, 184));
        g2.fillRect(archX + 6, archY + 1, archW - 12, 4);
        // Luz verde/ambar del arco de seguridad
        boolean entering = securityArea != null && securityArea.getWaitingToEnterCount() > 0;
        g2.setColor(entering ? new Color(250, 204, 21) : new Color(34, 197, 94));
        g2.fillOval(L.centerAisleX - 3, archY + 1, 6, 4);

        // Plantas en las esquinas
        drawPlant(g2, L.waitX + 8, L.termY + 12);
        drawPlant(g2, L.waitX + L.waitW - 20, L.termY + 12);
        drawPlant(g2, L.waitX + 8, L.termEndY - 22);
        drawPlant(g2, L.waitX + L.waitW - 20, L.termEndY - 22);
    }

    private void drawBenchBlock(Graphics2D g2, int bx, int by, int bw, int count, int step, int seatW) {
        // Sombra suave bajo la banca
        g2.setColor(new Color(30, 58, 138, 35));
        g2.fillRoundRect(bx + 2, by + 18, bw - 2, 7, 4, 4);

        // Barra metalica central que une la fila de asientos
        g2.setColor(new Color(100, 116, 139));
        g2.fillRoundRect(bx, by + 10, bw, 5, 3, 3);

        for (int s = 0; s < count; s++) {
            int sx = bx + 2 + s * step + (step - seatW) / 2;
            // Respaldo azul marino
            g2.setColor(new Color(30, 64, 175));
            g2.fillRoundRect(sx, by, seatW, 7, 4, 4);
            // Cojin ergonomico azul
            g2.setColor(new Color(96, 165, 250));
            g2.fillRoundRect(sx + 1, by + 6, seatW - 2, 14, 4, 4);
            g2.setColor(new Color(147, 197, 253));
            g2.fillRoundRect(sx + 3, by + 8, seatW - 6, 6, 3, 3);
            // Descansabrazos metalicos
            g2.setColor(new Color(148, 163, 184));
            g2.fillRect(sx - 1, by + 5, 2, 13);
            g2.fillRect(sx + seatW - 1, by + 5, 2, 13);
        }
    }

    // Puerta de Abordaje (GATE A1) arriba a la derecha de la terminal
    private void drawBoardingGateInterior(Graphics2D g2, AirportLayout L) {
        int gateWait = localTower != null ? localTower.getPassengersWaitingToBoard() : 0;
        boolean bridgeBusy = localTower != null && localTower.isBridgeBusy();

        g2.setColor(new Color(245, 243, 255));
        g2.fillRoundRect(L.rightX, L.gateY, L.rightW, L.gateH, 10, 10);
        g2.setColor(new Color(124, 58, 237));
        g2.setStroke(new BasicStroke(1.8f));
        g2.drawRoundRect(L.rightX, L.gateY, L.rightW, L.gateH, 10, 10);

        g2.setColor(new Color(76, 29, 149));
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        g2.drawString("PUERTA ABORDAJE (GATE A1)", L.rightX + 8, L.gateY + 16);
        g2.setColor(new Color(91, 33, 182));
        g2.setFont(new Font("SansSerif", Font.PLAIN, 9));
        g2.drawString(String.format("Fila: %d | Pasarela: %d/1", gateWait, bridgeBusy ? 1 : 0),
                L.rightX + 8, L.gateY + 28);

        // Mostrador de pase de abordar y unifilas
        g2.setColor(new Color(109, 40, 217));
        g2.fillRoundRect(L.rightX + 10, L.gateY + 33, Math.min(76, L.rightW - 20), 9, 4, 4);
        g2.setColor(new Color(167, 139, 250));
        g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 0, new float[]{4, 3}, 0));
        g2.drawLine(L.rightX + 12, L.gateY + L.gateH - 10, L.rightX + L.rightW - 12, L.gateY + L.gateH - 10);
    }

    // Sala de Descanso de Policias (duela de madera, sofa en L, mesa de cafe, lockers y barra 8h)
    private void drawPoliceBreakRoomInterior(Graphics2D g2, AirportLayout L) {
        int rx = L.rightX;
        int ry = L.restY;
        int rw = L.rightW;
        int rh = L.restH;

        // Piso calido de duela / madera en tablas horizontales
        g2.setColor(new Color(226, 200, 164));
        g2.fillRoundRect(rx, ry, rw, rh, 10, 10);
        for (int py = ry + 26; py < ry + rh - 4; py += 11) {
            g2.setColor(((py / 11) % 2 == 0) ? new Color(214, 184, 144) : new Color(222, 194, 156));
            g2.fillRect(rx + 3, py, rw - 6, 10);
            g2.setColor(new Color(185, 152, 112, 130));
            g2.drawLine(rx + 3, py, rx + rw - 3, py);
        }

        // Muro perimetral del cuarto de descanso
        g2.setColor(new Color(15, 118, 110));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(rx, ry, rw, rh, 10, 10);

        // Cabecera oscura con barra visual del turno de 8 horas
        g2.setColor(new Color(15, 23, 42, 230));
        g2.fillRoundRect(rx + 3, ry + 3, rw - 6, 24, 7, 7);
        g2.setColor(new Color(167, 243, 208));
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.drawString("DESCANSO | T#" + currentShiftNumber, rx + 8, ry + 14);

        // Barra de progreso del turno (0..8h)
        int barW = Math.min(92, rw / 2 - 8);
        int barX = rx + rw - barW - 8;
        int barY = ry + 7;
        g2.setColor(new Color(51, 65, 85));
        g2.fillRoundRect(barX, barY, barW, 12, 5, 5);
        int fillW = (int) ((hoursInCurrentShift / 8.0) * barW);
        Color barCol = hoursInCurrentShift >= 6 ? new Color(250, 204, 21) : new Color(34, 197, 94);
        g2.setColor(barCol);
        g2.fillRoundRect(barX, barY, Math.max(4, fillW), 12, 5, 5);
        g2.setColor(Color.WHITE);
        g2.setFont(new Font("SansSerif", Font.BOLD, 8));
        g2.drawString(hoursInCurrentShift + "/8h", barX + barW / 2 - 9, barY + 9);

        // Conteo de policias relevados (SHIFT_ENDED) para mostrar sin amontonar
        long endedCount = policeList.stream()
                .filter(p -> p.getStatus() == Police.Status.SHIFT_ENDED || p.getStatus() == Police.Status.STOPPED).count();
        g2.setColor(new Color(148, 163, 184));
        g2.setFont(new Font("SansSerif", Font.PLAIN, 8));
        g2.drawString("Relevados: " + endedCount, rx + 8, ry + 24);

        // 1. Sofa en L acolchado (esquina inferior izquierda)
        int sofaX = rx + 10;
        int sofaY = ry + 34;
        int sofaH = Math.max(42, rh - 44);
        int sofaW = Math.max(66, (int) (rw * 0.48));
        // Respaldo y cojines verticales del lado izquierdo
        g2.setColor(new Color(15, 118, 110));
        g2.fillRoundRect(sofaX, sofaY, 18, sofaH, 6, 6);
        g2.fillRoundRect(sofaX, sofaY + sofaH - 18, sofaW, 18, 6, 6);
        g2.setColor(new Color(20, 184, 166));
        g2.fillRoundRect(sofaX + 5, sofaY + 3, 12, sofaH - 20, 4, 4);
        g2.fillRoundRect(sofaX + 16, sofaY + sofaH - 15, sofaW - 19, 12, 4, 4);

        // Mesa de centro de madera con dos tazas de cafe
        int tblX = sofaX + 28;
        int tblY = sofaY + 8;
        int tblW = Math.max(28, sofaW - 34);
        int tblH = Math.max(20, sofaH - 34);
        g2.setColor(new Color(120, 53, 15));
        g2.fillRoundRect(tblX, tblY, tblW, tblH, 5, 5);
        g2.setColor(new Color(161, 98, 7));
        g2.fillRoundRect(tblX + 2, tblY + 2, tblW - 4, tblH - 4, 4, 4);
        // Tazas de cafe
        g2.setColor(Color.WHITE);
        g2.fillOval(tblX + 5, tblY + 5, 6, 6);
        g2.fillOval(tblX + tblW - 12, tblY + tblH - 11, 6, 6);
        g2.setColor(new Color(92, 45, 12));
        g2.fillOval(tblX + 6, tblY + 6, 4, 4);
        g2.fillOval(tblX + tblW - 11, tblY + tblH - 10, 4, 4);

        // 2. Barra de cafe / dispensador de agua (arriba a la derecha del cuarto)
        int coffeeX = rx + sofaW + 18;
        int coffeeW = Math.max(36, rw - sofaW - 38);
        g2.setColor(new Color(71, 85, 105));
        g2.fillRoundRect(coffeeX, ry + 32, coffeeW, 16, 4, 4);
        // Cafetera negra con LED rojo + garrafon azul de agua
        g2.setColor(new Color(15, 23, 42));
        g2.fillRoundRect(coffeeX + 4, ry + 34, 12, 12, 3, 3);
        g2.setColor(new Color(239, 68, 68));
        g2.fillOval(coffeeX + 12, ry + 36, 3, 3);
        g2.setColor(new Color(56, 189, 248));
        g2.fillOval(coffeeX + coffeeW - 15, ry + 34, 11, 11);

        // 3. Casilleros (Lockers) metalicos en la pared derecha
        int lockerX = rx + rw - 17;
        int lockerTop = ry + 32;
        int lockerCount = Math.max(3, (rh - 38) / 17);
        for (int k = 0; k < lockerCount; k++) {
            int ly = lockerTop + k * 16;
            if (ly + 14 > ry + rh - 4) {
                break;
            }
            g2.setColor(new Color(100, 116, 139));
            g2.fillRoundRect(lockerX, ly, 13, 14, 2, 2);
            g2.setColor(new Color(51, 65, 85));
            g2.drawRoundRect(lockerX, ly, 13, 14, 2, 2);
            g2.setColor(new Color(203, 213, 225));
            g2.drawLine(lockerX + 3, ly + 4, lockerX + 9, ly + 4);
            g2.drawLine(lockerX + 3, ly + 7, lockerX + 9, ly + 7);
        }
    }

    private void drawPlant(Graphics2D g2, int x, int y) {
        g2.setColor(new Color(180, 83, 9));
        g2.fillOval(x, y, 12, 12);
        g2.setColor(new Color(22, 163, 74));
        g2.fillOval(x - 2, y - 2, 9, 9);
        g2.fillOval(x + 4, y - 1, 9, 9);
        g2.fillOval(x + 1, y + 3, 9, 9);
    }

    // Pasarela / Jetway (Puerta de Abordaje -> Avion)
    private void drawJetwayBridge(Graphics2D g2, AirportLayout L) {
        boolean busy = localTower != null && localTower.isBridgeBusy();
        int jx = L.jetwayX;
        int jy = L.jetwayTopY;
        int jw = L.jetwayW;
        int jh = L.jetwayBotY - L.jetwayTopY;

        g2.setColor(new Color(15, 23, 42, 70));
        g2.fillRoundRect(jx + 4, jy + 3, jw, jh, 6, 6);
        g2.setColor(busy ? new Color(221, 214, 254) : new Color(226, 232, 240));
        g2.fillRoundRect(jx, jy, jw, jh, 6, 6);
        g2.setColor(busy ? new Color(124, 58, 237) : new Color(71, 85, 105));
        g2.setStroke(new BasicStroke(2f));
        g2.drawRoundRect(jx, jy, jw, jh, 6, 6);

        g2.setColor(new Color(148, 163, 184));
        g2.setStroke(new BasicStroke(1f));
        for (int ry = jy + 7; ry < jy + jh - 5; ry += 7) {
            g2.drawLine(jx + 3, ry, jx + jw - 3, ry);
        }

        g2.setColor(busy ? new Color(239, 68, 68) : new Color(34, 197, 94));
        g2.fillOval(jx + jw + 3, jy + jh / 2 - 4, 8, 8);
        g2.setColor(Color.WHITE);
        g2.drawOval(jx + jw + 3, jy + jh / 2 - 4, 8, 8);
    }

    // Zona inferior: acera, vialidad de llegada y estacionamiento
    private void drawEntranceAndParkingBackground(Graphics2D g2, AirportLayout L) {
        g2.setColor(new Color(203, 213, 225));
        g2.fillRect(0, L.extY, L.w, L.sidewalkH);
        g2.setColor(new Color(250, 204, 21));
        g2.fillRect(0, L.roadY - 4, L.w, 4);

        long arrivingCount = clients.stream().filter(c -> c.getStatus() == Client.Status.ARRIVING).count();
        int waitQueue = securityArea != null ? Math.max(securityArea.getWaitingToEnterCount(), (int) arrivingCount) : 0;
        g2.setColor(new Color(15, 23, 42));
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        g2.drawString("ENTRADA AEROPUERTO | Cola de acceso: " + waitQueue, 16, L.extY + 14);

        g2.setColor(new Color(51, 65, 85));
        g2.fillRect(0, L.roadY, L.w, L.roadH);
        g2.setColor(new Color(226, 232, 240));
        g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{14, 12}, 0));
        g2.drawLine(0, L.roadY + L.roadH / 2, L.w, L.roadY + L.roadH / 2);

        int crossX = L.centerAisleX - 28;
        g2.setColor(new Color(241, 245, 249, 210));
        for (int cx = crossX; cx < crossX + 56; cx += 10) {
            g2.fillRect(cx, L.roadY + 3, 5, L.roadH - 6);
        }

        g2.setColor(new Color(71, 85, 105));
        g2.fillRect(0, L.parkY, L.w, L.parkH);
        g2.setColor(new Color(100, 116, 139));
        g2.fillRect(0, L.parkY, L.w, 4);

        g2.setColor(new Color(74, 124, 89));
        g2.fillRoundRect(8, L.parkY + 8, 36, Math.max(24, L.parkH - 14), 8, 8);
        g2.fillRoundRect(L.w - 44, L.parkY + 8, 36, Math.max(24, L.parkH - 14), 8, 8);
        drawPlant(g2, 20, L.parkY + 14);
        drawPlant(g2, L.w - 32, L.parkY + 14);

        int stallStartX = 56;
        int stallEndX = L.w - 56;
        int stallW = 46;
        int stallCount = Math.max(6, (stallEndX - stallStartX) / stallW);
        BufferedImage[] carPalette = {imgCarBlue, imgCarRed, imgCarSilver, imgCarYellow};

        g2.setColor(new Color(241, 245, 249, 200));
        g2.setStroke(new BasicStroke(1.5f));
        for (int i = 0; i <= stallCount; i++) {
            int sx = stallStartX + i * stallW;
            g2.drawLine(sx, L.parkY + 6, sx, L.parkY + L.parkH - 4);
            if (i < stallCount && (i % 3 != 1)) {
                BufferedImage carImg = carPalette[i % carPalette.length];
                drawRotatedImage(g2, carImg, sx + stallW / 2, L.parkY + L.parkH / 2 + 2, 34, 20, -Math.PI / 2);
            }
        }
        g2.setColor(new Color(15, 23, 42, 210));
        int pTagW = 114;
        g2.fillRoundRect(L.w / 2 - pTagW / 2, L.parkY - 5, pTagW, 13, 6, 6);
        g2.setColor(new Color(226, 232, 240));
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.drawString("ESTACIONAMIENTO", L.w / 2 - pTagW / 2 + 12, L.parkY + 5);
    }

    // Dibujo de los coches circulando por la vialidad inferior
    private void drawMovingDropOffCars(Graphics2D g2, AirportLayout L) {
        BufferedImage[] movingSprites = {imgCarYellow, imgCarRed, imgCarSilver};
        int laneY = L.roadY + L.roadH / 2;
        for (int i = 0; i < movingCarX.length; i++) {
            int cx = (int) movingCarX[i];
            int cy = (i % 2 == 0) ? laneY - 8 : laneY + 8;
            if (movingSprites[i] != null) {
                g2.drawImage(movingSprites[i], cx - 22, cy - 12, 44, 24, null);
                if (movingCarPause[i] > 0) {
                    g2.setColor(new Color(239, 68, 68));
                    g2.fillOval(cx - 24, cy - 9, 5, 5);
                    g2.fillOval(cx - 24, cy + 4, 5, 5);
                }
            }
        }
    }

    // Dibujo de Clientes y Policias con patrullaje realista por pasillos
    private void drawClientsAndPolice(Graphics2D g2, AirportLayout L) {
        int waitCap = securityArea != null ? securityArea.getCapacity() : 15;

        // 1. Clientes sentados en la Sala de Espera y en la Sala de Investigacion
        List<Client> inWaitingRoom = securityArea != null ? securityArea.getWaitingSnapshot() : new ArrayList<>();
        List<float[]> seatedPositions = new ArrayList<>();
        int invMidX = L.invX + L.invW / 2 - 2;
        int invMidY = L.termY + 6 + 36 + (L.invH - 60) / 2;

        int waitingDrawn = 0;
        for (Client c : inWaitingRoom) {
            Client.Status st = c.getStatus();
            if (st == Client.Status.BEING_QUESTIONED || st == Client.Status.ARRESTED) {
                // Sentado en la silla derecha frente a la mesa de interrogatorio
                float tx = invMidX + 24;
                float ty = invMidY - 14;
                float[] pos = interpolatePosition(c.getName(), tx, ty);
                drawClientNode(g2, c, st, (int) pos[0], (int) pos[1], st == Client.Status.ARRESTED);
            } else if ((st == Client.Status.WAITING || st == Client.Status.WAITING_FOR_INVESTIGATION)
                    && waitingDrawn < waitCap && !L.seatCoords.isEmpty()) {
                int[] seat = L.seatCoords.get(waitingDrawn % L.seatCoords.size());
                float tx = seat[0] - 12;
                float ty = seat[1] - 14;
                waitingDrawn++;
                float[] pos = interpolatePosition(c.getName(), tx, ty);
                int cx = Math.max(L.waitX + 6, Math.min((int) pos[0], L.waitX + L.waitW - 28));
                int cy = Math.max(L.termY + 34, Math.min((int) pos[1], L.termEndY - 34));
                seatedPositions.add(new float[]{cx + 12, cy + 12});

                if (st == Client.Status.WAITING_FOR_INVESTIGATION) {
                    g2.setColor(new Color(245, 158, 11, 200));
                    g2.setStroke(new BasicStroke(2f));
                    g2.drawOval(cx - 3, cy - 3, 30, 30);
                }
                drawClientNode(g2, c, st, cx, cy, st == Client.Status.WAITING_FOR_INVESTIGATION);
            }
        }

        // 2. Clientes en la Entrada, Fila Puerta Abordaje, Pasarela y Celda de Detenidos
        int arrivingIdx = 0, readyIdx = 0, processedIdx = 0;
        List<Client> snapshotClients = new ArrayList<>(clients);
        for (Client c : snapshotClients) {
            Client.Status st = c.getStatus();
            if (st == Client.Status.ARRIVING) {
                int queueCols = Math.max(6, (L.w - 80) / 34);
                int col = arrivingIdx % queueCols;
                int row = (arrivingIdx / queueCols) % 2;
                float tx = 28 + col * 32;
                float ty = L.extY + 12 + row * 12;
                arrivingIdx++;
                float[] pos = interpolatePosition(c.getName(), tx, ty);
                drawClientNode(g2, c, st, (int) pos[0], (int) pos[1], false);
            } else if (st == Client.Status.READY_TO_BOARD) {
                int gCols = Math.max(4, (L.rightW - 18) / 34);
                int gRows = Math.max(2, (L.gateH - 52) / 31);
                int maxSlots = gCols * gRows;
                if (readyIdx < maxSlots) {
                    int col = readyIdx % gCols;
                    int row = readyIdx / gCols;
                    float tx = L.rightX + 10 + col * 34;
                    float ty = L.gateY + 44 + row * 30;
                    float[] pos = snapToZonePosition(c.getName(), tx, ty, L.rightX - 10);
                    drawClientNode(g2, c, st, (int) pos[0], (int) pos[1], false);
                }
                readyIdx++;
            } else if (st == Client.Status.BOARDING) {
                float tx = L.jetwayX + 2;
                float ty = L.jetwayTopY + (L.jetwayBotY - L.jetwayTopY) * 0.50f - 12;
                float[] pos = interpolatePosition(c.getName(), tx, ty);
                drawClientNode(g2, c, st, (int) pos[0], (int) pos[1], true);
            } else if (st == Client.Status.PROCESSED) {
                int dCols = Math.max(3, (L.invW - 18) / 30);
                int col = processedIdx % dCols;
                int row = (processedIdx / dCols) % 2;
                float tx = L.invX + 10 + col * 28;
                float ty = L.detY + 30 + row * 24;
                processedIdx++;
                float[] pos = snapToZonePosition(c.getName(), tx, ty, L.invX);
                drawClientNode(g2, c, st, (int) pos[0], (int) pos[1], false);
            } else if (st == Client.Status.ON_BOARD || st == Client.Status.FLYING
                    || st == Client.Status.ARRIVED || st == Client.Status.TRANSFERRED
                    || st == Client.Status.CANCELLED) {
                agentPositions.remove(c.getName());
            }
        }

        // 3. Policias: filtrando SHIFT_ENDED para que solo queden los 2 mas recientes junto a casilleros
        List<Police> snapshotPolice = new ArrayList<>(policeList);
        List<Police> recentEnded = new ArrayList<>();
        for (int i = snapshotPolice.size() - 1; i >= 0; i--) {
            Police p = snapshotPolice.get(i);
            if (p.getStatus() == Police.Status.SHIFT_ENDED || p.getStatus() == Police.Status.STOPPED) {
                if (recentEnded.size() < 2) {
                    recentEnded.add(p);
                } else {
                    agentPositions.remove(p.getName());
                    policeWalkers.remove(p.getName());
                }
            }
        }

        int restIdx = 0;
        int endedIdx = 0;
        int patrolSeed = 0;
        for (Police p : snapshotPolice) {
            Police.Status pst = p.getStatus();
            String label = p.getName().replace("Policia-", "P");

            if (pst == Police.Status.SHIFT_ENDED || pst == Police.Status.STOPPED) {
                if (!recentEnded.contains(p)) {
                    continue; // los turnos antiguos desaparecen sin amontonarse

                }
                float tx = L.rightX + L.rightW - 46;
                float ty = L.restY + 52 + endedIdx * 34;
                endedIdx++;
                float[] pos = interpolatePosition(p.getName(), tx, ty);
                drawAgentSprite(g2, imgPolice, (int) pos[0], (int) pos[1], 22,
                        label + ":FIN", new Color(100, 116, 139));
            } else if (pst == Police.Status.INVESTIGATING || pst == Police.Status.WAITING_FOR_CLIENT) {
                // Sentado en la silla izquierda de la Sala de Investigacion
                float tx = invMidX - 48;
                float ty = invMidY - 14;
                float[] pos = interpolatePosition(p.getName(), tx, ty);
                drawAgentSprite(g2, imgPolice, (int) pos[0], (int) pos[1], 26,
                        pst == Police.Status.WAITING_FOR_CLIENT ? label + ":ESPERA" : label,
                        new Color(15, 23, 42));
            } else if (pst == Police.Status.RESTING) {
                // Sentado en el sofa del cuarto de descanso con burbuja Zzz
                int sofaX = L.rightX + 12;
                int sofaY = L.restY + 38;
                int sofaH = Math.max(42, L.restH - 44);
                float tx = (restIdx % 2 == 0) ? sofaX + 2 : sofaX + 24 + (restIdx / 2) * 26;
                float ty = (restIdx % 2 == 0) ? sofaY + 6 + (restIdx / 2) * 22 : sofaY + sofaH - 28;
                restIdx++;
                float[] pos = interpolatePosition(p.getName(), tx, ty);
                drawAgentSprite(g2, imgPolice, (int) pos[0], (int) pos[1], 24,
                        label, new Color(15, 118, 110));
                // Burbuja animada de descanso (Zzz)
                int bob = (animTick / 10) % 3;
                g2.setColor(new Color(15, 23, 42, 200));
                g2.fillRoundRect((int) pos[0] + 18, (int) pos[1] - 8 - bob, 22, 11, 5, 5);
                g2.setColor(new Color(167, 243, 208));
                g2.setFont(new Font("SansSerif", Font.BOLD, 8));
                g2.drawString("Zzz", (int) pos[0] + 21, (int) pos[1] - bob);
            } else {
                // PATROLLING / SIGNALING_SUSPECT: caminando por los pasillos entre filas de bancas
                PatrolWalker wlk = updatePoliceAislePatrol(p, L, seatedPositions, patrolSeed++);
                agentPositions.put(p.getName(), new float[]{wlk.x - 13, wlk.y - 13});

                // Cono de inspeccion suave cuando se detiene a revisar a un cliente sentado
                if (wlk.inspectPauseTicks > 0) {
                    double ang = Math.atan2(wlk.inspectTargetY - wlk.y, wlk.inspectTargetX - wlk.x);
                    int deg = (int) -Math.toDegrees(ang);
                    g2.setColor(new Color(56, 189, 248, 85));
                    g2.fill(new Arc2D.Double(wlk.x - 30, wlk.y - 30, 60, 60, deg - 24, 48, Arc2D.PIE));
                }

                boolean signaling = (pst == Police.Status.SIGNALING_SUSPECT);
                drawAgentSprite(g2, imgPolice, (int) (wlk.x - 13), (int) (wlk.y - 13), 26,
                        signaling ? label + ":¡SEÑAL!" : label,
                        signaling ? new Color(217, 119, 6) : new Color(15, 23, 42));
            }
        }

        // 4. Senal visual sobre la mesa de interrogatorio durante la revision
        if (securityArea != null) {
            Police invP = securityArea.getCurrentInvestigatingPolice();
            Client invC = securityArea.getCurrentQuestionedClient();
            if (invP != null && invC != null) {
                float[] pPos = agentPositions.get(invP.getName());
                float[] cPos = agentPositions.get(invC.getName());
                if (pPos != null && cPos != null) {
                    g2.setColor(new Color(239, 68, 68));
                    g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                            0, new float[]{4f, 4f}, animTick % 8));
                    g2.drawLine((int) pPos[0] + 24, (int) pPos[1] + 10, (int) cPos[0] + 2, (int) cPos[1] + 10);

                    String alertTag = invC.isTerrorist() ? "¡SOSPECHOSO 5%!" : "INTERROGATORIO";
                    g2.setFont(new Font("SansSerif", Font.BOLD, 8));
                    int tagW = g2.getFontMetrics().stringWidth(alertTag) + 10;
                    int tagX = L.invX + (L.invW - tagW) / 2;
                    int tagY = L.termY + L.invH - 28;
                    g2.setColor(new Color(220, 38, 38));
                    g2.fillRoundRect(tagX, tagY, tagW, 13, 6, 6);
                    g2.setColor(Color.WHITE);
                    g2.drawString(alertTag, tagX + 5, tagY + 9);
                }
            }
        }
    }

    // Logica de movimiento realista por los pasillos horizontales y verticales de la Sala de Espera
    private PatrolWalker updatePoliceAislePatrol(Police p, AirportLayout L,
            List<float[]> seatedPositions, int seedIdx) {
        PatrolWalker w = policeWalkers.computeIfAbsent(p.getName(), k -> new PatrolWalker());

        if (!w.initialized) {
            w.aisleRow = seedIdx % L.aisleY.length;
            w.aisleCol = (seedIdx % 2 == 0) ? 1 : ((seedIdx % 3 == 0) ? 0 : 2);
            w.x = L.aisleX[w.aisleCol];
            w.y = L.aisleY[w.aisleRow];
            pickNextAisleWaypoint(w, L);
            w.initialized = true;
            return w;
        }

        // Asegurar que quede dentro de la sala si se redimensiono la ventana
        w.x = Math.max(L.aisleX[0], Math.min(w.x, L.aisleX[2]));
        w.y = Math.max(L.aisleY[0], Math.min(w.y, L.aisleY[L.aisleY.length - 1]));

        if (w.inspectCooldown > 0) {
            w.inspectCooldown--;
        }
        if (w.inspectPauseTicks > 0) {
            w.inspectPauseTicks--;
            return w;
        }

        // Avanzar a velocidad constante por el pasillo hacia el siguiente nodo
        float dx = w.targetX - w.x;
        float dy = w.targetY - w.y;
        float dist = (float) Math.hypot(dx, dy);
        float speed = 2.0f;

        if (dist <= speed) {
            w.x = w.targetX;
            w.y = w.targetY;
            pickNextAisleWaypoint(w, L);
        } else {
            w.x += (dx / dist) * speed;
            w.y += (dy / dist) * speed;

            // Pausa breve de inspeccion al pasar frente a un cliente sentado en las bancas adyacentes
            if (w.inspectCooldown == 0 && !seatedPositions.isEmpty()) {
                for (float[] seat : seatedPositions) {
                    float sDist = (float) Math.hypot(seat[0] - w.x, seat[1] - w.y);
                    if (sDist < 34f) {
                        w.inspectPauseTicks = 18;
                        w.inspectCooldown = 65;
                        w.inspectTargetX = seat[0];
                        w.inspectTargetY = seat[1];
                        break;
                    }
                }
            }
        }
        return w;
    }

    private void pickNextAisleWaypoint(PatrolWalker w, AirportLayout L) {
        // Alternar tramos horizontales (entre filas de bancas) y verticales (pasillo central o laterales)
        if (w.horizontalStep) {
            int nextCol;
            if (w.aisleCol == 0) {
                nextCol = animRng.nextBoolean() ? 1 : 2;
            } else if (w.aisleCol == 2) {
                nextCol = animRng.nextBoolean() ? 1 : 0;
            } else {
                nextCol = animRng.nextBoolean() ? 0 : 2;
            }
            w.aisleCol = nextCol;
            w.targetX = L.aisleX[w.aisleCol];
            w.targetY = L.aisleY[Math.min(w.aisleRow, L.aisleY.length - 1)];
        } else {
            int nextRow = animRng.nextInt(L.aisleY.length);
            if (nextRow == w.aisleRow && L.aisleY.length > 1) {
                nextRow = (w.aisleRow + 1) % L.aisleY.length;
            }
            w.aisleRow = nextRow;
            w.targetX = L.aisleX[w.aisleCol];
            w.targetY = L.aisleY[w.aisleRow];
        }
        w.horizontalStep = !w.horizontalStep;
    }

    // Dibujo de todos los Aviones (locales y recibidos del nodo remoto) + radio con la Torre
    private void drawAirplanesAndSignals(Graphics2D g2, AirportLayout L) {
        List<Airplane> allPlanes = new ArrayList<>(airplanes);
        if (remoteTower != null) {
            allPlanes.addAll(remoteTower.getReceivedAirplanes());
        }

        int dockCx = L.jetwayX + L.jetwayW / 2;
        int dockCy = L.taxiwayY + 24;
        int runwayCy = L.runwayY + L.runwayH / 2;
        int towerCx = L.towerX + L.towerSize / 2;
        int towerCy = L.towerY + L.towerSize / 2;

        int waitPlaneIdx = 0;
        int loadingIdx = 0;
        for (Airplane plane : allPlanes) {
            Airplane.Status st = plane.getStatus();
            if (st == Airplane.Status.FINISHED) {
                agentPositions.remove(plane.getName());
                planeProgress.remove(plane.getName());
                continue;
            }

            float targetX, targetY, targetAngle = 0f;
            float scale = 1.0f;
            boolean drawShadowOffset = false;
            boolean radioWithTower = false;

            if (st == Airplane.Status.WAITING_RUNWAY) {
                targetX = L.remoteX + L.remoteW + 58 + waitPlaneIdx * 92;
                targetY = L.taxiwayY + 26;
                targetAngle = 0f;
                waitPlaneIdx++;
            } else if (st == Airplane.Status.LOADING) {
                targetX = dockCx - loadingIdx * 108;
                targetY = dockCy;
                targetAngle = 0f;
                loadingIdx++;
            } else if (st == Airplane.Status.TAKING_OFF) {
                float prog = planeProgress.getOrDefault(plane.getName(), 0f) + 0.045f;
                if (prog > 1f) {
                    prog = 1f;
                }
                planeProgress.put(plane.getName(), prog);
                targetX = 70 + prog * (L.towerX - 165);
                targetY = runwayCy;
                targetAngle = 0f;
                radioWithTower = true;
            } else if (st == Airplane.Status.FLYING_LOCAL) {
                float prog = planeProgress.getOrDefault(plane.getName(), 0.25f) + 0.03f;
                if (prog > 1.15f) {
                    prog = 0.05f;
                }
                planeProgress.put(plane.getName(), prog);
                targetX = 60 + prog * (L.towerX - 110);
                targetY = Math.max(16, runwayCy - 4);
                targetAngle = -0.10f;
                scale = 1.15f;
                drawShadowOffset = true;
            } else if (st == Airplane.Status.SERIALIZING || st == Airplane.Status.IN_TRANSIT) {
                float prog = planeProgress.getOrDefault(plane.getName(), 0f) + 0.035f;
                if (prog > 1f) {
                    prog = 0.15f;
                }
                planeProgress.put(plane.getName(), prog);
                targetX = L.remoteX + L.remoteW - 20 - prog * 95;
                targetY = runwayCy;
                targetAngle = (float) Math.PI;
                scale = 0.92f;
                drawShadowOffset = true;
            } else {
                float prog = planeProgress.getOrDefault(plane.getName(), 0f) + 0.03f;
                if (prog > 1f) {
                    prog = 1f;
                }
                planeProgress.put(plane.getName(), prog);
                targetX = 80 + prog * (L.towerX - 240);
                targetY = (st == Airplane.Status.LANDING) ? runwayCy : L.taxiwayY + 20;
                targetAngle = 0f;
                radioWithTower = true;
            }

            float[] pos = (st == Airplane.Status.TAKING_OFF || st == Airplane.Status.FLYING_LOCAL
                    || st == Airplane.Status.LANDING || st == Airplane.Status.IN_TRANSIT)
                            ? interpolatePositionFast(plane.getName(), targetX, targetY)
                            : interpolatePosition(plane.getName(), targetX, targetY);
            float curAngle = planeAngles.getOrDefault(plane.getName(), targetAngle);
            curAngle += (targetAngle - curAngle) * 0.25f;
            planeAngles.put(plane.getName(), curAngle);

            if (radioWithTower) {
                g2.setColor(new Color(56, 189, 248, 180));
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        0, new float[]{4, 4}, animTick % 8));
                g2.drawLine(towerCx, towerCy, (int) pos[0], (int) pos[1]);
            }

            if (st == Airplane.Status.TAKING_OFF || st == Airplane.Status.FLYING_LOCAL) {
                g2.setColor(new Color(255, 255, 255, 130));
                g2.setStroke(new BasicStroke(2.5f));
                g2.drawLine((int) pos[0] - 48, (int) pos[1] - 6, (int) pos[0] - 24, (int) pos[1] - 6);
                g2.drawLine((int) pos[0] - 48, (int) pos[1] + 6, (int) pos[0] - 24, (int) pos[1] + 6);
            }

            int pw = (int) (68 * scale);
            int ph = (int) (50 * scale);

            if (drawShadowOffset) {
                g2.setColor(new Color(15, 23, 42, 65));
                g2.fill(new Ellipse2D.Float(pos[0] - pw / 3f + 8, pos[1] + 18, pw * 0.65f, ph * 0.35f));
            }

            drawRotatedImage(g2, imgAirplane, (int) pos[0], (int) pos[1], pw, ph, curAngle);

            String pTag = String.format("%s %d/%d %s",
                    plane.getName().replace("Avion-", "A"),
                    plane.getPassengerCount(), plane.getSeats(), shortAirplaneStatus(st));
            g2.setFont(new Font("SansSerif", Font.BOLD, 8));
            int tw = g2.getFontMetrics().stringWidth(pTag) + 8;
            int tx = (int) pos[0] - tw / 2;
            int ty = (st == Airplane.Status.LOADING) ? (int) pos[1] - ph / 2 - 11 : (int) pos[1] + ph / 2 - 3;
            Color bg = (st == Airplane.Status.IN_TRANSIT || st == Airplane.Status.SERIALIZING)
                    ? new Color(126, 34, 206)
                    : (st == Airplane.Status.TAKING_OFF || st == Airplane.Status.FLYING_LOCAL
                            ? new Color(2, 132, 199) : new Color(15, 23, 42, 220));
            g2.setColor(bg);
            g2.fillRoundRect(tx, ty, tw, 12, 6, 6);
            g2.setColor(Color.WHITE);
            g2.drawString(pTag, tx + 4, ty + 9);
        }
    }

    private void drawRotatedImage(Graphics2D g2, BufferedImage img, int cx, int cy, int w, int h, double angleRad) {
        if (img == null) {
            return;
        }
        AffineTransform old = g2.getTransform();
        g2.translate(cx, cy);
        g2.rotate(angleRad);
        g2.drawImage(img, -w / 2, -h / 2, w, h, null);
        g2.setTransform(old);
    }

    private void drawClientNode(Graphics2D g2, Client c, Client.Status st, int x, int y, boolean showStatusText) {
        BufferedImage sprite = c.isTerrorist() ? imgTerrorist : imgClient;
        String id = c.getName().replace("Cliente-", "C");
        String tag = showStatusText ? id + ":" + shortClientStatus(st) : id;
        drawAgentSprite(g2, sprite, x, y, 24, tag,
                c.isTerrorist() ? new Color(220, 38, 38) : new Color(37, 99, 235));
    }

    private float[] snapToZonePosition(String key, float targetX, float targetY, int minZoneX) {
        float[] pos = agentPositions.get(key);
        if (pos == null || pos[0] < minZoneX) {
            pos = new float[]{targetX, targetY};
            agentPositions.put(key, pos);
            return pos;
        }
        return interpolatePosition(key, targetX, targetY);
    }

    private float[] interpolatePosition(String key, float targetX, float targetY) {
        float[] pos = agentPositions.get(key);
        if (pos == null) {
            pos = new float[]{targetX, targetY};
            agentPositions.put(key, pos);
        } else {
            pos[0] += (targetX - pos[0]) * 0.25f;
            pos[1] += (targetY - pos[1]) * 0.25f;
        }
        return pos;
    }

    private float[] interpolatePositionFast(String key, float targetX, float targetY) {
        float[] pos = agentPositions.get(key);
        if (pos == null) {
            pos = new float[]{targetX, targetY};
            agentPositions.put(key, pos);
        } else {
            pos[0] += (targetX - pos[0]) * 0.45f;
            pos[1] += (targetY - pos[1]) * 0.55f;
        }
        return pos;
    }

    private void drawAgentSprite(Graphics2D g2, BufferedImage sprite, int x, int y, int size,
            String tag, Color tagColor) {
        if (sprite != null) {
            g2.drawImage(sprite, x, y, size, size, null);
        }
        g2.setFont(new Font("SansSerif", Font.BOLD, 8));
        FontMetrics fm = g2.getFontMetrics();
        int tw = fm.stringWidth(tag) + 6;
        g2.setColor(tagColor);
        g2.fillRoundRect(x + size / 2 - tw / 2, y + size - 1, tw, 11, 5, 5);
        g2.setColor(Color.WHITE);
        g2.drawString(tag, x + size / 2 - tw / 2 + 3, y + size + 8);
    }

    private String shortClientStatus(Client.Status s) {
        switch (s) {
            case ARRIVING:
                return "COLA";
            case WAITING:
                return "ESPERA";
            case WAITING_FOR_INVESTIGATION:
                return "CUPO";
            case BEING_QUESTIONED:
                return "INTERROG";
            case READY_TO_BOARD:
                return "LISTO";
            case ARRESTED:
                return "ARRESTO";
            case PROCESSED:
                return "DETENIDO";
            case BOARDING:
                return "PASARELA";
            case ON_BOARD:
                return "ABORDO";
            case FLYING:
                return "VUELO";
            case ARRIVED:
                return "DESTINO";
            case TRANSFERRED:
                return "REMOTO";
            default:
                return "CANCEL";
        }
    }

    private String shortPoliceStatus(Police.Status s) {
        switch (s) {
            case PATROLLING:
                return "PATRULLA";
            case SIGNALING_SUSPECT:
                return "¡SEÑAL!";
            case WAITING_FOR_CLIENT:
                return "ESPERA";
            case INVESTIGATING:
                return "INTERROG";
            case RESTING:
                return "DESCANSO";
            case SHIFT_ENDED:
                return "FIN_8H";
            default:
                return "STOP";
        }
    }

    private String shortAirplaneStatus(Airplane.Status s) {
        switch (s) {
            case WAITING_RUNWAY:
                return "RODAJE";
            case LOADING:
                return "ABORD";
            case TAKING_OFF:
                return "DESPEGUE";
            case FLYING_LOCAL:
                return "VOLANDO";
            case SERIALIZING:
                return "TCP_SER";
            case IN_TRANSIT:
                return "REMOTO";
            case LANDING:
                return "ATERRIZA";
            case DISEMBARKING:
                return "DESEMB";
            default:
                return "FIN";
        }
    }

    private String shortTowerStatus(ControlTower.Status s) {
        switch (s) {
            case MONITORING:
                return "MON";
            case HOLDING:
                return "HOLD";
            case ASSIGNING_RUNWAY:
                return "ASIGNA";
            case AUTHORIZING_TAKEOFF:
                return "DESPEG";
            default:
                return "STOP";
        }
    }

    // Barra inferior de leyenda de todos los agentes
    private void drawLegendBar(Graphics2D g2, AirportLayout L) {
        int barY = L.usableH;
        g2.setColor(new Color(15, 23, 42));
        g2.fillRect(0, barY, L.w, L.legendH);

        int x = 12;
        int cy = barY + 21;
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));

        g2.drawImage(imgClient, x, barY + 6, 22, 22, null);
        g2.setColor(Color.WHITE);
        g2.drawString("Cliente", x + 25, cy);
        x += 78;

        g2.drawImage(imgTerrorist, x, barY + 6, 22, 22, null);
        g2.setColor(new Color(252, 165, 165));
        g2.drawString("Terrorista 5%", x + 25, cy);
        x += 108;

        g2.drawImage(imgPolice, x, barY + 6, 22, 22, null);
        g2.setColor(new Color(147, 197, 253));
        g2.drawString("Policía (Turno 8h)", 310, barY + 25);

        String signal = securityArea != null ? securityArea.getLastSuspectSignal() : "Sin alertas";
        g2.setColor(new Color(250, 204, 21));
        g2.setFont(new Font("SansSerif", Font.BOLD, 10));
        g2.drawString(signal, 430, barY + 25);
    }

    // ===== Campo aereo: torre, agente distribuido, pista, vuelos, red y hangar =====
    private void drawAirfield(Graphics2D g2, int w, int top, int h) {
        int gap = 8, leftW = 190, x = 12 + leftW + gap;
        int areaW = w - x - 12;
        int rowH = (h - gap) / 2;
        int rowB = top + rowH + gap;
        int skyW = (areaW - gap) / 2, runwayW = (areaW - gap) * 62 / 100;
        int netX = x + skyW + gap, hangarX = x + runwayW + gap;
        int netW = areaW - skyW - gap, hangarW = areaW - runwayW - gap;

        List<Airplane> all = new ArrayList<>(airplanes);
        all.addAll(localTower.getReceivedAirplanes());
        List<Airplane> onRunway = localTower.getRunwaySnapshot();
        List<Airplane> sky = new ArrayList<>(), net = new ArrayList<>(), hangar = new ArrayList<>();
        Set<String> alive = new HashSet<>();
        for (Airplane p : all) {
            if (p.isDone() || onRunway.contains(p)) {
                continue;
            }
            switch (p.getStatus()) {
                case TAKING_OFF, FLYING_LOCAL, WAITING_LANDING ->
                    sky.add(p);
                case SERIALIZING, IN_TRANSIT, RETURNING ->
                    net.add(p);
                default ->
                    hangar.add(p); // PARKED, WAITING_RUNWAY
            }
        }

        // Torre y agente distribuido
        ControlTower.Status ts = localTower.getStatus();
        boolean holding = ts == ControlTower.Status.HOLDING;
        drawZoneBox(g2, 12, top, leftW, rowH, "6. Torre " + fit(g2, localTower.getCode(), 80),
                "Aviones esperando pista: " + localTower.getPlanesWaitingRunway(),
                holding ? new Color(254, 243, 199) : Color.WHITE,
                holding ? new Color(217, 119, 6) : new Color(100, 116, 139), null);
        drawTower(g2, 18, top + 6, holding);
        drawPill(g2, ts.name(), 22, top + rowH - 26, holding ? new Color(217, 119, 6) : new Color(51, 65, 85));

        ControlTower.NetStatus ns = localTower.getNetStatus();
        Color nc = switch (ns) {
            case OK_SENT ->
                new Color(22, 163, 74);
            case WAIT_SENT ->
                new Color(217, 119, 6);
            case REJECT_SENT, STOPPED ->
                new Color(220, 38, 38);
            default ->
                new Color(8, 145, 178);
        };
        drawZoneBox(g2, 12, rowB, leftW, rowH, "7. Agente Distribuido",
                "OK " + localTower.getFlightsReceived() + " | WAIT " + localTower.getFlightsHeld()
                + " | REJECT " + localTower.getFlightsRejected(), new Color(236, 254, 255), nc, null);
        g2.setColor(nc);
        g2.fillOval(22, rowB + 10, 14, 14);
        drawPill(g2, ns.name(), 22, rowB + 38, nc);
        g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
        g2.setColor(new Color(51, 65, 85));
        if (rowH > 92) {
            g2.drawString(fit(g2, localTower.getLastReceivedText(), leftW - 22), 22, rowB + 72);
        }

        // Zonas
        drawZoneBox(g2, x, top, skyW, rowH, "8. Vuelos locales (" + sky.size() + ")",
                "Volando o esperando pista para aterrizar", new Color(224, 242, 254), new Color(14, 165, 233), null);
        g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
        drawZoneBox(g2, netX, top, netW, rowH, "9. Red TCP: otros nodos (" + net.size() + ")",
                fit(g2, "Enviados: " + localTower.getFlightsSent() + " | " + localTower.getLastSentText(), netW - 44),
                new Color(243, 232, 255), new Color(147, 51, 234), null);
        int m = localTower.getRunwayCapacity();
        drawZoneBox(g2, x, rowB, runwayW, rowH,
                String.format("10. Pista (Búfer %d / %d)", onRunway.size(), m),
                "m = " + m + " de " + ControlTower.MAX_RUNWAY,
                new Color(226, 232, 240), new Color(71, 85, 105), null);
        drawZoneBox(g2, hangarX, rowB, hangarW, rowH, "11. Sin pista (" + hangar.size() + ")",
                "Estacionados o pidiendo pista", new Color(254, 252, 232), new Color(202, 138, 4), null);

        // Lugares de la pista: cada avion conserva el suyo mientras la ocupa
        runwaySlots.keySet().retainAll(onRunway);
        for (Airplane p : onRunway) {
            for (int i = 0; i < m && !runwaySlots.containsKey(p); i++) {
                if (!runwaySlots.containsValue(i)) {
                    runwaySlots.put(p, i);
                }
            }
        }
        int cols = m <= 5 ? m : 5, rows = (m + 4) / 5;
        int slotW = (runwayW - 16) / cols, slotH = (rowH - 42) / rows;
        for (int i = 0; i < m; i++) {
            int sx = x + 8 + (i % cols) * slotW, sy = rowB + 37 + (i / cols) * slotH;
            g2.setColor(new Color(71, 85, 105));
            g2.fillRoundRect(sx + 2, sy + 1, slotW - 4, slotH - 3, 8, 8);
            g2.setColor(new Color(203, 213, 225));
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{8f, 6f}, 0));
            g2.drawLine(sx + 8, sy + slotH - 8, sx + slotW - 8, sy + slotH - 8);
        }
        g2.setStroke(new BasicStroke(1f));
        for (Map.Entry<Airplane, Integer> en : runwaySlots.entrySet()) {
            int i = en.getValue();
            drawPlane(g2, en.getKey(), x + 8 + (i % cols) * slotW + slotW / 2f,
                    rowB + 37 + (i / cols) * slotH + slotH / 2f - 2, slotW - 8, slotH, alive);
        }
        drawPlaneGroup(g2, sky, x, top, skyW, rowH, true, alive);
        drawPlaneGroup(g2, net, netX, top, netW, rowH, true, alive);
        drawPlaneGroup(g2, hangar, hangarX, rowB, hangarW, rowH, false, alive);
        agentPositions.keySet().removeIf(k -> k.startsWith("plane:") && !alive.contains(k));
    }

    // Reparte aviones en una zona; los que no caben se resumen como "+N"
    private void drawPlaneGroup(Graphics2D g2, List<Airplane> group, int x, int y, int w, int h,
            boolean moving, Set<String> alive) {
        int cellW = 92, cellH = 44;
        int cols = Math.max(1, (w - 12) / cellW), rows = Math.max(1, (h - 38) / cellH);
        int fits = cols * rows;
        for (int i = 0; i < group.size() && i < fits; i++) {
            float sway = moving ? (float) Math.sin(animTick * 0.12 + i) * 7 : 0;
            drawPlane(g2, group.get(i), x + 6 + (i % cols) * cellW + cellW / 2f + sway,
                    y + 38 + (i / cols) * cellH + cellH / 2f - 3, cellW - 4, cellH, alive);
        }
        if (group.size() > fits) {
            drawPill(g2, "+" + (group.size() - fits), x + w - 40, y + 6, new Color(51, 65, 85));
        }
    }

    private void drawPlane(Graphics2D g2, Airplane p, float cx, float cy, int maxW, int maxH, Set<String> alive) {
        String key = "plane:" + System.identityHashCode(p);
        alive.add(key);
        float[] pos = interpolatePosition(key, cx, cy);
        Airplane.Status st = p.getStatus();
        Color color = switch (st) {
            case LOADING, DISEMBARKING ->
                new Color(37, 99, 235);
            case FLYING_LOCAL, TAKING_OFF ->
                new Color(2, 132, 199);
            case SERIALIZING, IN_TRANSIT ->
                new Color(126, 34, 206);
            case WAITING_LANDING, WAITING_RUNWAY ->
                new Color(217, 119, 6);
            case LANDING ->
                new Color(22, 163, 74);
            default ->
                new Color(100, 116, 139);
        };
        boolean small = maxH < 44;
        AffineTransform saved = g2.getTransform();
        g2.translate(pos[0], pos[1] - (small ? 5 : 9));
        if (small) {
            g2.scale(0.7, 0.7);
        }
        Path2D body = new Path2D.Float();
        body.moveTo(17, 0);
        body.curveTo(13, -4, 6, -4, 3, -4);
        body.lineTo(-5, -13);
        body.lineTo(-9, -13);
        body.lineTo(-5, -4);
        body.lineTo(-12, -3);
        body.lineTo(-16, -8);
        body.lineTo(-18, -8);
        body.lineTo(-16, 0);
        body.lineTo(-18, 8);
        body.lineTo(-16, 8);
        body.lineTo(-12, 3);
        body.lineTo(-5, 4);
        body.lineTo(-9, 13);
        body.lineTo(-5, 13);
        body.lineTo(3, 4);
        body.curveTo(6, 4, 13, 4, 17, 0);
        body.closePath();
        g2.setColor(Color.WHITE);
        g2.setStroke(new BasicStroke(2f));
        g2.draw(body);
        g2.setColor(color);
        g2.fill(body);
        g2.setTransform(saved);

        String text = p.getName().replace("Avion-", "A") + " " + shortPlaneStatus(st);
        if (p.usesSeats()) {
            text += " " + p.getPassengerCount() + "/" + p.getSeats();
        }
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        if (p.usesSeats() && g2.getFontMetrics().stringWidth(text) > maxW - 8) { // sin espacio: solo asientos
            text = p.getName().replace("Avion-", "A") + " " + p.getPassengerCount() + "/" + p.getSeats();
        }
        text = fit(g2, text, maxW - 8);
        int tw = g2.getFontMetrics().stringWidth(text) + 6;
        drawPill(g2, text, (int) pos[0] - tw / 2, (int) pos[1] + (small ? 1 : 6), color);
    }

    private String shortPlaneStatus(Airplane.Status st) {
        return switch (st) {
            case WAITING_RUNWAY ->
                "PIDE";
            case LOADING ->
                "CARGA";
            case TAKING_OFF ->
                "DESPEGA";
            case FLYING_LOCAL ->
                "VUELA";
            case SERIALIZING, IN_TRANSIT ->
                "ENVIA";
            case WAITING_LANDING ->
                "ESPERA";
            case LANDING ->
                "ATERRIZA";
            case DISEMBARKING ->
                "BAJAN";
            case RETURNING ->
                "REGRESA";
            case PARKED ->
                "PARADO";
            default ->
                "FIN";
        };
    }

    private void drawPill(Graphics2D g2, String text, int x, int y, Color color) {
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        int tw = g2.getFontMetrics().stringWidth(text) + 6;
        g2.setColor(color);
        g2.fillRoundRect(x, y, tw, 12, 6, 6);
        g2.setColor(Color.WHITE);
        g2.drawString(text, x + 3, y + 9);
    }

    // Recorta un texto con "..." para que no se salga de su caja
    private String fit(Graphics2D g2, String text, int maxW) {
        FontMetrics fm = g2.getFontMetrics();
        if (fm.stringWidth(text) <= maxW) {
            return text;
        }
        String cut = text;
        while (!cut.isEmpty() && fm.stringWidth(cut + "...") > maxW) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "...";
    }

    private void drawTower(Graphics2D g2, int x, int y, boolean alert) {
        g2.setColor(new Color(71, 85, 105));
        g2.fillRect(x + 9, y + 12, 8, 18);
        g2.setColor(alert ? new Color(217, 119, 6) : new Color(14, 165, 233));
        g2.fillRoundRect(x + 2, y + 3, 22, 10, 4, 4);
        g2.setColor(new Color(220, 38, 38));
        if (animTick % 20 < 10) {
            g2.fillOval(x + 11, y - 2, 4, 4);
        }
    }
}
