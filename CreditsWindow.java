import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

// Ventana de creditos del proyecto con tematica navidena
public class CreditsWindow extends JFrame {

    private static CreditsWindow activeInstance;

    private static final String[] TEAM_MEMBERS = {
        "Uriel Arturo Monarrez Cervantes",
        "Kenzo Matoo Lopez",
        "David Paricio Avalos Molinar",
        "Carlos Santiago Cruz Diaz"
    };

    private CreditsWindow() {
        super("Créditos - AeroSim9");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setResizable(false);
        setLayout(new BorderLayout(0, 0));

        add(buildHeaderBanner(), BorderLayout.NORTH);
        add(buildBodyContent(), BorderLayout.CENTER);
        add(buildFooterBanner(), BorderLayout.SOUTH);

        pack();
        setSize(500, getHeight());
        setLocationRelativeTo(null);
    }

    // Abre o enfoca la ventana de creditos
    public static void showCredits(Component parent) {
        if (activeInstance != null && activeInstance.isDisplayable()) {
            activeInstance.setLocationRelativeTo(parent);
            activeInstance.toFront();
            activeInstance.requestFocus();
            return;
        }
        activeInstance = new CreditsWindow();
        activeInstance.setLocationRelativeTo(parent);
        activeInstance.setVisible(true);
    }

    private JPanel buildHeaderBanner() {
        JPanel header = new JPanel(new BorderLayout(4, 4)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setPaint(new GradientPaint(0, 0, new Color(15, 23, 42), getWidth(), getHeight(), new Color(20, 83, 45)));
                g2.fillRect(0, 0, getWidth(), getHeight());

                // Luces festivas en la parte superior
                Color[] lights = {
                    new Color(239, 68, 68),
                    new Color(250, 204, 21),
                    new Color(34, 197, 94),
                    new Color(56, 189, 248)
                };
                for (int i = 0; i < 14; i++) {
                    int lx = 18 + i * 35;
                    int ly = (i % 2 == 0) ? 7 : 11;
                    g2.setColor(lights[i % lights.length]);
                    g2.fillOval(lx, ly, 7, 7);
                }
                g2.dispose();
            }
        };
        header.setBorder(BorderFactory.createEmptyBorder(22, 18, 14, 18));

        JLabel title = new JLabel("AeroSim9 — Simulador de Aeropuerto", SwingConstants.CENTER);
        title.setForeground(Color.WHITE);
        title.setFont(new Font("SansSerif", Font.BOLD, 18));

        JLabel subtitle = new JLabel("Créditos del Proyecto Final", SwingConstants.CENTER);
        subtitle.setForeground(new Color(250, 204, 21));
        subtitle.setFont(new Font("SansSerif", Font.BOLD, 12));

        header.add(title, BorderLayout.CENTER);
        header.add(subtitle, BorderLayout.SOUTH);
        return header;
    }

    private JPanel buildBodyContent() {
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBackground(new Color(248, 250, 252));
        body.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));

        // Tarjeta de integrantes
        JPanel teamCard = new JPanel(new GridLayout(TEAM_MEMBERS.length, 1, 0, 6));
        teamCard.setBackground(Color.WHITE);
        teamCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(
                        BorderFactory.createLineBorder(new Color(22, 101, 52), 1),
                        "Integrantes del Equipo"),
                BorderFactory.createEmptyBorder(8, 12, 10, 12)));

        for (String member : TEAM_MEMBERS) {
            JLabel lbl = new JLabel("• " + member);
            lbl.setFont(new Font("SansSerif", Font.BOLD, 13));
            lbl.setForeground(new Color(15, 23, 42));
            teamCard.add(lbl);
        }

        // Tarjeta de datos academicos
        JPanel infoCard = new JPanel(new GridLayout(4, 1, 0, 6));
        infoCard.setBackground(Color.WHITE);
        infoCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(
                        BorderFactory.createLineBorder(new Color(185, 28, 28), 1),
                        "Información Académica"),
                BorderFactory.createEmptyBorder(8, 12, 10, 12)));

        infoCard.add(createInfoLabel("Carrera: ", "Ingeniería en Sistemas y Gráficas Computacionales"));
        infoCard.add(createInfoLabel("Materia: ", "Fundamentos de Programación en Paralelo"));
        infoCard.add(createInfoLabel("Profesor: ", "Juan Carlos López Pimentel"));
        infoCard.add(createInfoLabel("Fecha: ", "02/12/2026"));

        body.add(createLogoCard());
        body.add(Box.createRigidArea(new Dimension(0, 12)));
        body.add(teamCard);
        body.add(Box.createRigidArea(new Dimension(0, 12)));
        body.add(infoCard);
        return body;
    }

    private JPanel createLogoCard() {
        JPanel logoCard = new JPanel(new BorderLayout());
        logoCard.setBackground(Color.WHITE);
        logoCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(203, 213, 225), 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)));

        JLabel logoLabel = new JLabel("", SwingConstants.CENTER);
        BufferedImage logo = loadLogoImage();
        if (logo != null) {
            int targetHeight = 110;
            int targetWidth = Math.max(1, (int) Math.round((double) logo.getWidth() * targetHeight / logo.getHeight()));
            Image scaled = logo.getScaledInstance(targetWidth, targetHeight, Image.SCALE_SMOOTH);
            logoLabel.setIcon(new ImageIcon(scaled));
        } else {
            logoLabel.setText("Universidad Panamericana");
            logoLabel.setFont(new Font("SansSerif", Font.BOLD, 14));
            logoLabel.setForeground(new Color(148, 120, 66));
        }

        logoCard.add(logoLabel, BorderLayout.CENTER);
        return logoCard;
    }

    private BufferedImage loadLogoImage() {
        File file = new File("assets", "LogoUP.jpg");
        try {
            if (file.isFile()) {
                return ImageIO.read(file);
            }
            URL resource = CreditsWindow.class.getResource("/assets/LogoUP.jpg");
            if (resource != null) {
                return ImageIO.read(resource);
            }
        } catch (IOException ignored) {
            // Si falla la lectura del archivo, se muestra el texto de respaldo.
        }
        return null;
    }

    private JLabel createInfoLabel(String key, String value) {
        JLabel lbl = new JLabel("<html><b>" + key + "</b>" + value + "</html>");
        lbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        lbl.setForeground(new Color(30, 41, 59));
        return lbl;
    }

    private JPanel buildFooterBanner() {
        JPanel footer = new JPanel(new BorderLayout(8, 8)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setPaint(new GradientPaint(0, 0, new Color(153, 27, 27), getWidth(), 0, new Color(185, 28, 28)));
                g2.fillRect(0, 0, getWidth(), getHeight());

                // Copos decorativos pintados en el fondo
                g2.setColor(new Color(255, 255, 255, 70));
                int[][] flakes = {{24, 14}, {66, 36}, {112, 12}, {380, 14}, {424, 34}, {468, 16}};
                for (int[] f : flakes) {
                    g2.drawLine(f[0] - 5, f[1], f[0] + 5, f[1]);
                    g2.drawLine(f[0], f[1] - 5, f[0], f[1] + 5);
                    g2.drawLine(f[0] - 3, f[1] - 3, f[0] + 3, f[1] + 3);
                    g2.drawLine(f[0] - 3, f[1] + 3, f[0] + 3, f[1] - 3);
                }
                g2.dispose();
            }
        };
        footer.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));

        JLabel festive = new JLabel("MERRY JINGLE BELLS!!", SwingConstants.CENTER);
        festive.setForeground(new Color(254, 240, 138));
        festive.setFont(new Font("SansSerif", Font.BOLD, 18));

        JButton btnClose = new JButton("Cerrar");
        btnClose.setFocusPainted(false);
        btnClose.setBackground(new Color(20, 83, 45));
        btnClose.setForeground(Color.WHITE);
        btnClose.setFont(new Font("SansSerif", Font.BOLD, 12));
        btnClose.addActionListener(e -> dispose());

        JPanel btnWrap = new JPanel();
        btnWrap.setOpaque(false);
        btnWrap.add(btnClose);

        footer.add(festive, BorderLayout.CENTER);
        footer.add(btnWrap, BorderLayout.EAST);
        return footer;
    }
}
