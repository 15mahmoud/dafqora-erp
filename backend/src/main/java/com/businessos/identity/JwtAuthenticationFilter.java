package com.businessos.identity;

import com.businessos.common.ApiResponse;
import com.businessos.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final AuthSessionLookupRepository sessionLookupRepository;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(JwtService jwtService,
                                   AuthSessionLookupRepository sessionLookupRepository,
                                   ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.sessionLookupRepository = sessionLookupRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            String header = request.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) {
                filterChain.doFilter(request, response);
                return;
            }

            String token = header.substring(7).trim();
            if (token.isEmpty()) {
                filterChain.doFilter(request, response);
                return;
            }

            AuthenticatedUser parsed;
            try {
                parsed = jwtService.parseAndValidate(token);
            } catch (Exception ex) {
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "INVALID_TOKEN", "رمز المصادقة غير صالح أو منتهي الصلاحية");
                return;
            }

            if (parsed.tokenType() == JwtTokenType.TENANT_SELECTION) {
                var auth = new UsernamePasswordAuthenticationToken(
                        parsed,
                        null,
                        List.of(new SimpleGrantedAuthority("SCOPE_TENANT_SELECTION")));
                SecurityContextHolder.getContext().setAuthentication(auth);
                filterChain.doFilter(request, response);
                return;
            }

            // ACCESS token: re-validate live user, membership, and tenant operational status
            Optional<AuthSessionLookupRepository.SessionMembershipView> sessionOpt =
                    sessionLookupRepository.findSessionMembership(parsed.userId(), parsed.tenantId());

            if (sessionOpt.isEmpty()) {
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "SESSION_INVALID", "الجلسة غير صالحة");
                return;
            }

            var session = sessionOpt.get();
            if (!session.userActive() || !session.membershipActive()) {
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "MEMBERSHIP_INACTIVE", "تم إيقاف الحساب أو العضوية في هذه المنشأة");
                return;
            }

            if (!session.tenantStatus().isOperational()) {
                writeError(response, HttpServletResponse.SC_FORBIDDEN,
                        "TENANT_SUSPENDED", "تم تعليق المنشأة ولا يمكن الوصول إليها حالياً");
                return;
            }

            // Reflect live role from DB rather than trusting stale JWT role claim
            AuthenticatedUser livePrincipal = new AuthenticatedUser(
                    parsed.userId(),
                    parsed.tenantId(),
                    session.membershipId(),
                    session.role(),
                    JwtTokenType.ACCESS);

            TenantContext.set(parsed.tenantId().toString());

            List<GrantedAuthority> authorities = List.of(
                    new SimpleGrantedAuthority(session.role().name()),
                    new SimpleGrantedAuthority("SCOPE_TENANT_ACCESS")
            );

            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(livePrincipal, null, authorities));

            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }
    }

    private void writeError(HttpServletResponse response,
                            int status,
                            String code,
                            String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.error(code, message)));
    }
}
