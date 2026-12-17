import com.paranoiaworks.sse.CryptFile;
import com.paranoiaworks.sse.Encryptor;
import com.paranoiaworks.sse.MessageHandler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Calls the user's installed Paranoia engine without launching its GUI. */
public final class EncBridge {
    static final class Progress extends MessageHandler {
        private int previous = -1;
        @Override public void print(String text, java.awt.Color color, boolean bold) { }
        @Override public void println(String text, java.awt.Color color, boolean bold) { }
        @Override public void setProgress(int value) {
            if (value != previous) { System.out.println("PROGRESS:" + value); previous = value; }
        }
    }
    public static void main(String[] args) {
        Encryptor engine = null;
        char[] password = null;
        int exitCode = 0;
        try {
            if (args.length < 3) throw new IllegalArgumentException("mode input output [algorithm]");
            String encoded = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            if (encoded == null) throw new IllegalArgumentException("Password input is missing");
            password = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8).toCharArray();
            Encryptor.setLocale(Locale.ENGLISH);
            engine = new Encryptor(password, args.length > 3 ? Integer.parseInt(args[3]) : 0, 3, true);
            File input = new File(args[1]);
            File output = new File(args[2]);
            if (!output.isDirectory()) throw new IOException("Output directory does not exist");
            Progress progress = new Progress();
            progress.setInpuFileSize(input.length());
            List<Object> logs = new ArrayList<>();
            long errors;
            if (args[0].equals("encrypt")) errors = engine.zipAndEncryptFile(input, true, progress, output, logs);
            else if (args[0].equals("decrypt")) errors = engine.unzipAndDecryptFile(new CryptFile(input.getAbsolutePath()), progress, output, logs);
            else throw new IllegalArgumentException("Unknown mode");
            if (errors != 0) throw new IOException("Integrity verification failed: " + errors);
            System.out.println("SUCCESS");
        } catch (Throwable error) {
            System.err.println("ENC_ERROR:" + error.getClass().getSimpleName() + ":" + error.getMessage());
            exitCode = 2;
        } finally {
            if (engine != null) engine.wipeMasterKeys();
            if (password != null) Arrays.fill(password, '\0');
        }
        // Paranoia's native decryption executor may keep non-daemon threads alive.
        // This bridge runs one file per process; explicitly end it after cleanup.
        System.exit(exitCode);
    }
}
