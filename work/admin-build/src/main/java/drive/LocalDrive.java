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
        if (args.length > 0 && (args[0].equals("add-user") || args[0].equals("grant-admin"))) {
            try {
                if (args.length != 2) throw new IllegalArgumentException("Usage: drive " + args[0] + " USERNAME");
                Accounts.validateName(args[1]);
                var accounts = new Accounts(new Database(Database.dataDirectory()), passwordEncoder());
                if (args[0].equals("grant-admin")) {
                    accounts.grantAdmin(args[1]);
                    System.out.println("Admin access enabled for " + args[1] + ". Sign in at http://127.0.0.1:8787/admin");
                } else {
                    addUser(accounts, args[1]);
                }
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
    static Pbkdf2PasswordEncoder passwordEncoder() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    private static void addUser(Accounts accounts, String username) throws IOException {
        Console console = System.console();
        char[] password;
        if (console == null) {
            String line = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            password = line == null ? new char[0] : line.toCharArray();
        } else {
            password = console.readPassword("New password for %s (at least 12 characters): ", username);
        }
        if (password == null) throw new IllegalArgumentException("A password is required.");
        try {
            accounts.createLocal(username, CharBuffer.wrap(password));
            System.out.println("Created account " + username + ".");
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
