export const UNAUTHORIZED = 401

export function isUnauthorized(status) {
    return status === UNAUTHORIZED
}

export function goToLogin() {
    const { pathname, search } = window.location
    const here = pathname + search
    window.location.assign(
        pathname === "/login"
            ? here
            : `/login?redirect=${encodeURIComponent(here)}`,
    )
}
