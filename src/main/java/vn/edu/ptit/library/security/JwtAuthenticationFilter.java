package vn.edu.ptit.library.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.edu.ptit.library.user.repository.UserRepository;

import java.io.IOException;
import java.util.Collections;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final UserRepository userRepository;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        try {
            String jwt = resolveToken(request);

            if (StringUtils.hasText(jwt) && tokenProvider.validateToken(jwt)) {
                authenticate(request, tokenProvider.getClaims(jwt));
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context", ex);
        }

        filterChain.doFilter(request, response);
    }

    /**
     * Đặt người dùng của token vào SecurityContext. Trạng thái và vai trò đọc lại từ DB để khoá thẻ /
     * đổi vai trò có hiệu lực ngay, không phải đợi token hết hạn; tài khoản bị khoá thì không xác thực.
     */
    private void authenticate(HttpServletRequest request, Claims claims) {
        UUID userId = UUID.fromString(claims.getSubject());
        UserRepository.AccountState account = userRepository.findAccountStateById(userId).orElse(null);
        if (account == null || isBlocked(account.getStatus())) {
            return;
        }
        String role = account.getRole();

        CustomUserDetails userDetails = CustomUserDetails.builder()
                .id(userId)
                .email(claims.get("email", String.class))
                .userCode(claims.get("userCode", String.class))
                .role(role)
                .status("ACTIVE")
                .build();

        String auth = (role != null && role.startsWith("ROLE_")) ? role : "ROLE_" + role;
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                userDetails,
                null,
                Collections.singletonList(new SimpleGrantedAuthority(auth))
        );
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    /** Cùng quy tắc với đăng nhập Microsoft và nghiệp vụ mượn: LOCKED / INACTIVE là bị chặn. */
    private static boolean isBlocked(String status) {
        return "LOCKED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status);
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
