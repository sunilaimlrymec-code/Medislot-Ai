export const dashboardPaths = Object.freeze({
  PATIENT: '/patient/dashboard',
  DOCTOR: '/doctor/dashboard',
  ADMIN: '/admin/dashboard',
})

export function sessionFromLogin({ accessToken, tokenType, expiresIn } = {}) {
  try {
    if (tokenType !== 'Bearer' || typeof accessToken !== 'string' ||
        !Number.isSafeInteger(expiresIn) || expiresIn <= 0) return null
    const parts = accessToken.split('.')
    if (parts.length !== 3 || !parts.every((part) => /^[\w-]+$/.test(part))) return null

    // This reads navigation metadata only. Gateway and Patient Service validate the signature.
    const { sub, role, exp } = JSON.parse(atob(parts[1].replaceAll('-', '+').replaceAll('_', '/')))
    if (typeof sub !== 'string' || !sub || !Object.hasOwn(dashboardPaths, role) ||
        typeof role !== 'string' || !Number.isSafeInteger(exp) ||
        !Number.isSafeInteger(exp * 1000) || exp * 1000 <= Date.now()) return null

    return { accessToken, expiresAt: exp * 1000, user: { userId: sub, role } }
  } catch {
    return null
  }
}
