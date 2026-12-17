import { ErrorState, Skeleton } from './Primitives.jsx'
import { requestMessage } from '../../services/api.js'

export function ReadState({ result, label, children }) {
  if (result.loading) return <Skeleton className="read-skeleton" label={`Loading ${label}`} />
  if (result.error) {
    return <ErrorState title={`Could not load ${label}`} asHeading="h2" onRetry={result.retry}>
      {requestMessage(result.error)}
    </ErrorState>
  }
  return result.data ? children(result.data) : null
}
