package dev.pulse.installer;

import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.file.Path;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;

/** Double-clickable installer UI, with a CLI mode for unattended installation and integration tests. */
public final class PulseInstaller {
    private PulseInstaller() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                SwingUtilities.invokeLater(PulseInstaller::showUi);
                return;
            }
            System.err.println("Grafik arayüz bulunamadı. Sessiz kurulum için --cli kullanın.");
            printHelp();
            System.exit(2);
            return;
        }
        try {
            runCli(args);
        } catch (Exception e) {
            System.err.println("Pulse kurulumu başarısız: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void runCli(String[] args) throws Exception {
        Path minecraft = defaultMinecraftDir();
        Path runtimeArchive = null;
        Installer.Platform platform = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--cli" -> { }
                case "--minecraft-dir" -> minecraft = Path.of(value(args, ++i, arg));
                case "--runtime-archive" -> runtimeArchive = Path.of(value(args, ++i, arg));
                case "--platform" -> platform = Installer.byId(value(args, ++i, arg));
                case "--help", "-h" -> {
                    printHelp();
                    return;
                }
                default -> {
                    if (arg.startsWith("--minecraft-dir=")) minecraft = Path.of(arg.substring("--minecraft-dir=".length()));
                    else if (arg.startsWith("--runtime-archive=")) runtimeArchive = Path.of(arg.substring("--runtime-archive=".length()));
                    else if (arg.startsWith("--platform=")) platform = Installer.byId(arg.substring("--platform=".length()));
                    else throw new IllegalArgumentException("Bilinmeyen parametre: " + arg + "\nKullanım için --help yazın.");
                }
            }
        }
        Installer installer = platform == null
                ? new Installer(System.out::println)
                : new Installer(System.out::println, platform);
        Installer.Result result = installer.install(minecraft, runtimeArchive);
        System.out.println("PROFILE_ID=" + result.profileId());
        System.out.println("MINECRAFT_DIR=" + result.minecraftDir());
        System.out.println("GAME_DIR=" + result.gameDir());
        System.out.println("JAVA=" + result.javaExecutable());
    }

    private static String value(String[] args, int index, String option) {
        if (index >= args.length) throw new IllegalArgumentException(option + " için bir yol gerekli");
        return args[index];
    }

    private static void printHelp() {
        System.out.println("Pulse Installer " + Installer.INSTALLER_VERSION + " — resmî Minecraft launcher profili kurar");
        System.out.println("  java -jar pulse-installer-" + Installer.INSTALLER_VERSION
                + ".jar --cli [--minecraft-dir YOL] [--runtime-archive JBR-ARŞİVİ] [--platform ID]");
        System.out.println("  --runtime-archive yerel bir JBR arşivi kullanır; SHA-512 yine doğrulanır.");
        System.out.println("  --platform yalnızca test için: başka bir platformun runtime'ını kur.");
    }

    static Path defaultMinecraftDir() {
        String home = System.getProperty("user.home");
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            return appData == null ? Path.of(home, "AppData", "Roaming", ".minecraft") : Path.of(appData, ".minecraft");
        }
        if (os.contains("mac")) return Path.of(home, "Library", "Application Support", "minecraft");
        return Path.of(home, ".minecraft");
    }

    private static void showUi() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // The default Swing look and feel is sufficient.
        }
        JFrame frame = new JFrame("Pulse " + Installer.MINECRAFT_VERSION + " Kurucusu");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setMinimumSize(new Dimension(680, 470));

        JPanel content = new JPanel(new BorderLayout(12, 12));
        content.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
        JLabel title = new JLabel("Pulse — Minecraft için canlı mod yükleyici");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        content.add(title, BorderLayout.NORTH);

        JTextArea log = new JTextArea();
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setText("Bu kurucu özel bir launcher DEĞİLDİR. Resmî Minecraft launcher'a ayrı bir Pulse profili ekler.\n"
                + "Oyun dosyaların ve diğer profillerin korunur; Pulse kendi izole oyun klasörünü kullanır.\n\n");
        content.add(new JScrollPane(log), BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(8, 8));
        JPanel location = new JPanel(new BorderLayout(8, 8));
        JTextField directory = new JTextField(defaultMinecraftDir().toString());
        JButton browse = new JButton("Gözat…");
        location.add(new JLabel("Minecraft klasörü:"), BorderLayout.WEST);
        location.add(directory, BorderLayout.CENTER);
        location.add(browse, BorderLayout.EAST);
        bottom.add(location, BorderLayout.NORTH);

        JProgressBar progress = new JProgressBar();
        progress.setIndeterminate(false);
        JPanel actions = new JPanel(new BorderLayout(8, 8));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton open = new JButton("Launcher klasörünü aç");
        open.setEnabled(false);
        JButton install = new JButton("Pulse'ı kur");
        buttons.add(open);
        buttons.add(install);
        actions.add(progress, BorderLayout.CENTER);
        actions.add(buttons, BorderLayout.EAST);
        bottom.add(actions, BorderLayout.SOUTH);
        content.add(bottom, BorderLayout.SOUTH);

        browse.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser(directory.getText());
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
                directory.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        open.addActionListener(e -> {
            try {
                Desktop.getDesktop().open(Path.of(directory.getText()).toFile());
            } catch (Exception error) {
                JOptionPane.showMessageDialog(frame, error.getMessage(), "Klasör açılamadı", JOptionPane.ERROR_MESSAGE);
            }
        });
        install.addActionListener(e -> {
            Path target = Path.of(directory.getText());
            install.setEnabled(false);
            browse.setEnabled(false);
            directory.setEditable(false);
            progress.setIndeterminate(true);
            new SwingWorker<Installer.Result, Void>() {
                @Override
                protected Installer.Result doInBackground() throws Exception {
                    return new Installer(line -> SwingUtilities.invokeLater(() -> {
                        log.append(line + "\n");
                        log.setCaretPosition(log.getDocument().getLength());
                    })).install(target, null);
                }

                @Override
                protected void done() {
                    progress.setIndeterminate(false);
                    install.setEnabled(true);
                    browse.setEnabled(true);
                    directory.setEditable(true);
                    try {
                        Installer.Result result = get();
                        progress.setValue(100);
                        open.setEnabled(true);
                        JOptionPane.showMessageDialog(frame,
                                "Kurulum tamamlandı.\nResmî launcher'ı açıp ‘" + Installer.PROFILE_NAME + "’ profilini seç.",
                                "Pulse kuruldu", JOptionPane.INFORMATION_MESSAGE);
                    } catch (Exception error) {
                        Throwable cause = error.getCause() == null ? error : error.getCause();
                        log.append("HATA: " + cause + "\n");
                        JOptionPane.showMessageDialog(frame, cause.getMessage(), "Pulse kurulamadı", JOptionPane.ERROR_MESSAGE);
                    }
                }
            }.execute();
        });

        frame.setContentPane(content);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }
}
