import com.uniecosystem.Wire;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Properties;
import javax.net.ssl.*;

public final class InteropSender {
    public static void main(String[] arguments) throws Exception {
        Properties config = new Properties();
        try (InputStream file = new FileInputStream(arguments[0])) { config.load(file); }
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] { new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] certificates, String type) throws java.security.cert.CertificateException { throw new java.security.cert.CertificateException(); }
            public void checkServerTrusted(X509Certificate[] certificates, String type) throws java.security.cert.CertificateException {
                try {
                    StringBuilder fingerprint = new StringBuilder();
                    for (byte value : MessageDigest.getInstance("SHA-256").digest(certificates[0].getEncoded())) fingerprint.append(String.format("%02x", value & 255));
                    if (!fingerprint.toString().equals(config.getProperty("pin"))) throw new Exception("Pin mismatch");
                } catch (Exception failure) { throw new java.security.cert.CertificateException(failure); }
            }
        } }, null);
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("127.0.0.1", Integer.parseInt(config.getProperty("port")))) {
            socket.setEnabledProtocols(new String[] { "TLSv1.3" });
            socket.startHandshake();
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            DataInputStream input = new DataInputStream(socket.getInputStream());
            output.writeInt(Wire.MAGIC);
            output.write(config.getProperty("id").getBytes(StandardCharsets.US_ASCII));
            output.write(Base64.getDecoder().decode(config.getProperty("secret")));
            if (input.readUnsignedByte() != 1) throw new AssertionError("Authorization failed");
            Wire.Item item = new Wire.Item(1, "Java → Windows: नमस्ते 🌍".getBytes(StandardCharsets.UTF_8), 1000);
            Wire.write(output, item, 1000);
            if (input.readInt() != Wire.ACK || input.readLong() != item.id.getMostSignificantBits() || input.readLong() != item.id.getLeastSignificantBits() || input.readUnsignedByte() != 1) throw new AssertionError("Delivery failed");
            System.out.println("Java negotiated " + socket.getSession().getProtocol() + ", delivered Unicode text");
        }
    }
}
