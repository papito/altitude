/**
 * A 401 (no session, or one expired, revoked or of an account since deactivated or deleted) sends the window
 * to the login, which returns to this page. The server's `HX-Redirect` covers htmx requests; the
 * client handles every 401, axios calls included, so no refused request is left reported as an
 * error. One that the page made with nobody asking (`isUnasked`, `http/client.js`) sends it nowhere: what
 * somebody does next does.
 */
export const UNAUTHORIZED = 401

export function isUnauthorized(status) {
    return status === UNAUTHORIZED
}

/**
 * Returns to this page's path and query, never a partial's. The migration page can be open at the login's own address, which
 * already says where to return.
 */
export function goToLogin() {
    const { pathname, search } = window.location
    const here = pathname + search
    window.location.assign(
        pathname === "/login"
            ? here
            : `/login?redirect=${encodeURIComponent(here)}`,
    )
}
