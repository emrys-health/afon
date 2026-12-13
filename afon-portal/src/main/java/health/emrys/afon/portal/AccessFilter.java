package health.emrys.afon.portal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;

/**
 * Keeps out all but the browser that the deployer signed in.  The API only reads: one that changes something would also have to keep out the pages of
 * other ports of this machine, which {@code SameSite} lets send the cookie.
 * <ul>
 *   <li>the {@code Host} of a request must be a loopback name, so that no web page can reach the portal by pointing a name of its own at 127.0.0.1;</li>
 *   <li>{@code /login?token=} swaps the token of this launch for a cookie, which {@code /api} needs.</li>
 * </ul>
 */
@Component
class AccessFilter extends OncePerRequestFilter {

    static final String COOKIE = "afon-portal";
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost");

    private final PortalSettings settings;

    AccessFilter(PortalSettings settings) {
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        if (!LOOPBACK.contains(request.getServerName())) {
            refuse(response, HttpServletResponse.SC_FORBIDDEN, "Unexpected host");
            return;
        }
        String path = request.getRequestURI();
        if (path.equals("/login")) {
            login(request, response);
            return;
        }
        if (path.startsWith("/api/")) {
            if (!signedIn(request)) {
                refuse(response, HttpServletResponse.SC_UNAUTHORIZED, "Open the sign in link that the portal printed when it started");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private void login(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!isToken(request.getParameter("token"))) {
            refuse(response, HttpServletResponse.SC_UNAUTHORIZED, "This sign in link is not that of the portal now running, which makes a new one at each "
                                                                 + "launch: open the link that it printed when it last started.");
            return;
        }
        Cookie cookie = new Cookie(COOKIE, settings.token());
        cookie.setHttpOnly(true);
        cookie.setPath("/");
        cookie.setAttribute("SameSite", "Strict");
        response.addCookie(cookie);
        // relative, so that the browser stays on the host and port it asked, eg that of the Vite dev server
        response.setStatus(HttpServletResponse.SC_FOUND);
        response.setHeader("Location", "/");
    }

    /**
     * Says why on the page, as {@code sendError} would show the error page of Spring, which says only the status.
     */
    private static void refuse(HttpServletResponse response, int status, String why) throws IOException {
        response.setStatus(status);
        response.setContentType("text/plain;charset=UTF-8");
        response.getWriter().write(why);
    }

    private boolean signedIn(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        return cookies != null && Arrays.stream(cookies).anyMatch(c -> c.getName().equals(COOKIE) && isToken(c.getValue()));
    }

    private boolean isToken(String value) {
        return value != null && MessageDigest.isEqual(value.getBytes(StandardCharsets.UTF_8), settings.token().getBytes(StandardCharsets.UTF_8));
    }
}
