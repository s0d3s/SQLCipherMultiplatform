import java.nio.file.Files;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

public final class Consumer {
    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory("sqlcipher-java-");
        var path = dir.resolve("probe.db");
        var props = new Properties();
        props.setProperty("create", "true");
        props.setProperty("key", "consumer-test");
        String url = "jdbc:sqlcipher:" + path;
        try {
            System.setProperty("sqlcipher.native.path", dir.resolve("missing-library").toString());
            try (var ignored = DriverManager.getConnection(url, props)) {
                throw new AssertionError("Missing provider was accepted");
            } catch (UnsatisfiedLinkError expected) {
                if (Files.exists(path)) throw new AssertionError("Database created without a provider");
            } finally {
                System.clearProperty("sqlcipher.native.path");
            }
            props.setProperty("key", "consumer-test");
            try (var db = DriverManager.getConnection(url, props);
                 var statement = db.createStatement()) {
                try (var rows = statement.executeQuery("PRAGMA cipher_status")) {
                    if (!rows.next() || rows.getInt(1) != 1) throw new AssertionError("Encryption inactive");
                }
                for (String query : new String[]{"PRAGMA cipher_version", "PRAGMA cipher_provider_version", "SELECT sqlite_version()"}) {
                    try (var rows = statement.executeQuery(query)) {
                        if (!rows.next() || rows.getString(1).isBlank()) throw new SQLException("Missing runtime version");
                        System.out.println(query + ": " + rows.getString(1));
                    }
                }
            }
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(dir.resolve("probe.db.sqlcipher-lock"));
            Files.delete(dir);
        }
    }
}
