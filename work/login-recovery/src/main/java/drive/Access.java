package drive;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;

@Configuration
class Access {
    @Bean
    UserDetailsService accounts(Database db) {
        return username -> db.sql.query("SELECT password_hash FROM users WHERE username = ?",
                        (rs, row) -> rs.getString(1), username)
                .stream().findFirst()
                .map(hash -> User.withUsername(username).password(hash).roles("USER").build())
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        var forbidden = new AccessDeniedHandlerImpl();
        return http.authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/login", "/drive.css").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/").permitAll())
                .exceptionHandling(errors -> errors.accessDeniedHandler((request, response, denial) -> {
                    if (denial instanceof CsrfException && "POST".equals(request.getMethod())
                            && "/login".equals(request.getServletPath())) {
                        response.sendRedirect(request.getContextPath() + "/login?expired",
                                HttpServletResponse.SC_SEE_OTHER);
                        return;
                    }
                    forbidden.handle(request, response, denial);
                }))
                .logout(out -> out.logoutSuccessUrl("/login?logout"))
                .headers(headers -> headers.contentSecurityPolicy(policy -> policy.policyDirectives(
                        "default-src 'self'; script-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")))
                .build();
    }
}
