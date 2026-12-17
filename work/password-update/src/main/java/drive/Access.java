package drive;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Access {
    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, Accounts accounts) throws Exception {
        var forbidden = new AccessDeniedHandlerImpl();
        var sessionCheck = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws IOException, ServletException {
                var auth = SecurityContextHolder.getContext().getAuthentication();
                if (auth != null && auth.getPrincipal() instanceof Accounts.Identity user && !accounts.current(user)) {
                    new SecurityContextLogoutHandler().logout(request, response, auth);
                    response.sendRedirect(request.getContextPath() + "/login?changed", HttpServletResponse.SC_SEE_OTHER);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
        return http.addFilterAfter(sessionCheck, SecurityContextHolderFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/login", "/drive.css").permitAll()
                        .requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/").permitAll())
                .exceptionHandling(errors -> errors.accessDeniedHandler((request, response, denial) -> {
                    if (denial instanceof CsrfException && "POST".equals(request.getMethod())
                            && ("/login".equals(request.getServletPath()) || request.getSession(false) == null)) {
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
