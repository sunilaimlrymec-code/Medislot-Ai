import axios from 'axios'

const gatewayPath = '/api/v1'
const publicPosts = new Set(['/auth/login', '/auth/register'])
const validationFields = ['email', 'password', 'displayName']
const doctorErrorCodes = new Set(['SCHEDULE_OVERLAP', 'SLOT_CONFLICT', 'PUBLICATION_PENDING',
  'PUBLICATION_COMMAND_CHANGED', 'DUPLICATE_DOCTOR_PROFILE', 'CONCURRENT_CHANGE'])

export const api = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL === gatewayPath ? import.meta.env.VITE_API_BASE_URL : gatewayPath,
  allowAbsoluteUrls: false,
  timeout: 10000,
})

function gatewayRoute(config) {
  const input = config.url ?? ''
  if (!/^\/(?!\/)[^\\#]*$/.test(input)) throw new Error('Invalid Gateway route.')
  const url = new URL(gatewayPath + input, window.location.origin)
  if (url.origin !== window.location.origin || !url.pathname.startsWith(gatewayPath + '/')) {
    throw new Error('Invalid Gateway route.')
  }
  return url.pathname.slice(gatewayPath.length)
}

export function connectAuthInterceptors(getToken, onUnauthorized) {
  const request = api.interceptors.request.use((config) => {
    const route = gatewayRoute(config)
    config.baseURL = gatewayPath
    config.allowAbsoluteUrls = false
    config.headers.delete('Authorization')
    const isPublic = config.method === 'post' && publicPosts.has(route)
    const token = isPublic ? null : getToken()
    if (token) config.headers.set('Authorization', `Bearer ${token}`)
    return config
  })

  const response = api.interceptors.response.use((result) => result, (error) => {
    const status = error.response?.status
    const authHeader = error.config?.headers?.get('Authorization')
    if (status === 401 && typeof authHeader === 'string' && authHeader.startsWith('Bearer ')) {
      onUnauthorized(authHeader.slice(7))
    }
    // Axios errors can contain the submitted password and Authorization header.
    const problem = new Error('The request could not be completed.')
    problem.status = status
    const code = error.response?.data?.code
    if (code === 'CONVERSATION_NOT_FOUND' || doctorErrorCodes.has(code)) problem.code = code
    problem.cancelled = axios.isCancel(error)
    const fields = error.response?.data?.fields
    problem.fields = Array.isArray(fields) ? validationFields.filter((field) => fields.includes(field)) : []
    return Promise.reject(problem)
  })

  return () => {
    api.interceptors.request.eject(request)
    api.interceptors.response.eject(response)
  }
}

export function requestMessage(error, operation) {
  switch (error.status) {
    case 400: return 'Check the form details and try again.'
    case 401: return operation === 'login' ? 'Email or password is incorrect.' : 'Your session has ended. Log in again.'
    case 403: return 'You do not have permission to access this resource.'
    case 404: return 'The requested resource is unavailable.'
    case 409: return operation === 'register' ? 'An account with that email already exists.' : 'The request conflicts with the current account state.'
    case 429: return 'Too many requests. Wait a moment and try again.'
    default: return error.status ? 'The service is unavailable right now. Try again later.' : 'Could not reach MediSlot AI. Check your connection and try again.'
  }
}
