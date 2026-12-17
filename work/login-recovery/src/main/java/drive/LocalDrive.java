package drive;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;

@SpringBootApplication
public class LocalDrive {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("add-user")) {
            try {
                addUser(args);
            } catch (IllegalArgumentException e) {
                System.err.println(e.getMessage());
                System.exit(2);
            }
            return;
        }
        SpringApplication.run(LocalDrive.class, args);
    }

    @Bean
    Database database() throws IOException {
        return new Database(Database.dataDirectory());
    }

    @Bean
    Pbkdf2PasswordEncoder passwordEncoder() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    private static void addUser(String[] args) throws IOException {
        if (args.length != 2 || !args[1].matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Usage: drive add-user USERNAME (1–64 letters, digits, dots, underscores or hyphens).");
        }
        Console console = System.console();
        char[] password;
        if (console == null) {
            String line = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            password = line == null ? new char[0] : line.toCharArray();
        } else {
            password = console.readPassword("New password for %s (at least 12 characters): ", args[1]);
        }
        if (password == null) throw new IllegalArgumentException("A password is required.");
        try {
            if (password.length < 12 || password.length > 256) {
                throw new IllegalArgumentException("Use a password between 12 and 256 characters.");
            }
            var encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
            new Database(Database.dataDirectory()).createUser(args[1], encoder.encode(CharBuffer.wrap(password)));
            System.out.println("Created account " + args[1] + ".");
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
